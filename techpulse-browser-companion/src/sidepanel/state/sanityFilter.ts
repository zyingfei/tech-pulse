import type { BrowserAnnotationResponse } from '../../shared/contracts/annotate';
import type { SanityFilterConfig } from '../../shared/contracts/config';
import type { CaptureDiagnostics, SanityFilterDiagnostics } from '../../shared/contracts/debug';
import type { PageShape } from '../../content/pageShape';

export type SanityFilterDecision = SanityFilterDiagnostics;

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

const buildCorroboration = (response: BrowserAnnotationResponse) => {
  const entityIds = new Set(response.pageEntities.map((entity) => entity.id));
  const supportingEntityIds = new Set<string>();
  const supportingSurfaces = new Set<string>();

  if (response.pageEntities.length === 1) {
    if (response.alternatives.length > 0) {
      supportingEntityIds.add(response.pageEntities[0].id);
      supportingSurfaces.add('alternatives');
    }
    if (response.memoryRecall.length > 0) {
      supportingEntityIds.add(response.pageEntities[0].id);
      supportingSurfaces.add('memoryRecall');
    }
  }

  return {
    supportingEntityIds,
    supportingSurfaceCount: supportingSurfaces.size,
  };
};

export const applySanityFilter = (
  response: BrowserAnnotationResponse,
  config: SanityFilterConfig,
  options: {
    enabled: boolean;
    shape: PageShape | null;
    capture: CaptureDiagnostics | null;
  },
): SanityFilterDecision => {
  const topEntityScore = getTopEntityScore(response);
  const resultDiversity = getResultDiversity(response);
  const { supportingEntityIds, supportingSurfaceCount } = buildCorroboration(response);
  const topEntity = [...response.pageEntities].sort((left, right) => right.score - left.score)[0];
  const topEntityCorroborated = topEntity ? supportingEntityIds.has(topEntity.id) : false;
  const corroboratedEntityCount = supportingEntityIds.size;
  const capturePenalty =
    options.capture?.kind === 'broad_hub' ? 0.25 : options.capture?.kind === 'thin_capture' ? 0.2 : 0;
  const appliedMinTopEntityScore =
    config.minTopEntityScore + (options.shape === 'list_like_coherent' ? 0.15 : 0) + capturePenalty;

  if (!config.enabled || !options.enabled) {
    return {
      suppressed: false,
      reason: 'none',
      topEntityScore,
      resultDiversity,
      appliedMinTopEntityScore,
      corroboratedEntityCount,
      supportingSurfaceCount,
      topEntityCorroborated,
      captureKind: options.capture?.kind ?? null,
    };
  }

  const weakTopEntityUncorroborated =
    topEntityScore < appliedMinTopEntityScore &&
    (resultDiversity < config.minResultDiversity || corroboratedEntityCount === 0);
  const broadHubUncorroborated =
    options.capture?.kind === 'broad_hub' &&
    !topEntityCorroborated &&
    topEntityScore < appliedMinTopEntityScore + 0.15;
  const thinCaptureUncorroborated =
    options.capture?.kind === 'thin_capture' &&
    !topEntityCorroborated &&
    (options.shape === 'list_like_coherent' || topEntityScore < appliedMinTopEntityScore + 0.1);

  const reason = broadHubUncorroborated
    ? 'broad_hub_uncorroborated'
    : thinCaptureUncorroborated
      ? 'thin_capture_uncorroborated'
      : weakTopEntityUncorroborated
        ? 'weak_top_entity_uncorroborated'
        : 'none';

  return {
    suppressed: reason !== 'none',
    reason,
    topEntityScore,
    resultDiversity,
    appliedMinTopEntityScore,
    corroboratedEntityCount,
    supportingSurfaceCount,
    topEntityCorroborated,
    captureKind: options.capture?.kind ?? null,
  };
};
