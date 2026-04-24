import type {
  AnnotationAlternative,
  AnnotationBridgeSuggestion,
  AnnotationEntity,
  AnnotationMemoryRecall,
  AnnotationRelation,
  AnnotationSearchLink,
  BrowserAnnotationResponse,
} from '../../shared/contracts/annotate';
import {
  DEFAULT_GROUPING_CONFIG,
  type GroupingConfig,
} from '../../shared/contracts/config';
import type { CardItem } from '../components/CardSection';
import type { CardCategory } from './panelState';
import { toSearchUrl } from '../../shared/deeplinks/search';

type SourceItem =
  | AnnotationEntity
  | AnnotationAlternative
  | AnnotationRelation
  | AnnotationBridgeSuggestion
  | AnnotationMemoryRecall
  | AnnotationSearchLink;

type AnnotationEntityWithReasonCodes = AnnotationEntity & {
  reasonCodes?: string[];
};

export interface GroupedCard extends CardItem {
  category: CardCategory;
  requestId: string | null;
  sourceItem: SourceItem;
}

export interface GroupedSection {
  anchorEntity: GroupedCard;
  items: GroupedCard[];
}

export interface GroupedView {
  anchors: GroupedSection[];
  moreToExplore: {
    entities: GroupedCard[];
    alternatives: GroupedCard[];
    bridgeSuggestions: GroupedCard[];
    graphRelations: GroupedCard[];
    searchLinks: GroupedCard[];
    memoryRecall: GroupedCard[];
  };
}

export interface OverviewSection {
  key: CardCategory;
  title: string;
  items: GroupedCard[];
}

const toDefaultActionUrl = (query: string | null | undefined): string | undefined => {
  const normalizedQuery = query?.trim();
  if (!normalizedQuery) {
    return undefined;
  }
  return toSearchUrl({ provider: 'google', query: normalizedQuery });
};

const categoryLabel = (category: CardCategory): string => {
  if (category === 'pageEntities') {
    return 'Page Entity';
  }
  if (category === 'alternatives') {
    return 'Alternative';
  }
  if (category === 'graphRelations') {
    return 'Graph Relation';
  }
  if (category === 'bridgeSuggestions') {
    return 'Bridge';
  }
  if (category === 'memoryRecall') {
    return 'Memory Recall';
  }
  return 'Search Link';
};

const createEntityCard = (requestId: string | null, item: AnnotationEntity): GroupedCard => ({
  category: 'pageEntities',
  requestId,
  label: categoryLabel('pageEntities'),
  sourceItem: item,
  id: item.id,
  title: item.label,
  description: item.description,
  reasonCodes: [],
  actionUrl: toDefaultActionUrl(item.label),
});

const normalizeReasonCodes = (value: unknown): string[] =>
  Array.isArray(value)
    ? value.filter((entry): entry is string => typeof entry === 'string' && entry.trim().length > 0)
    : [];

const normalizeCandidateSources = (value: unknown): string[] => {
  const entries = Array.isArray(value)
    ? value.filter((entry): entry is string => typeof entry === 'string' && entry.trim().length > 0)
    : [];
  return [...new Set(entries)];
};

const getEntityReasonCodes = (
  analysis: BrowserAnnotationResponse,
  item: AnnotationEntity,
): string[] => {
  const embeddedReasonCodes = normalizeReasonCodes((item as AnnotationEntityWithReasonCodes).reasonCodes);
  if (embeddedReasonCodes.length > 0) {
    return embeddedReasonCodes;
  }

  const recommendations = Array.isArray(analysis.recommendations) ? analysis.recommendations : [];
  return normalizeReasonCodes(
    recommendations.find((recommendation) => recommendation.entityId === item.id)?.reasonCodes,
  );
};

const getEntityCandidateSources = (
  analysis: BrowserAnnotationResponse,
  item: AnnotationEntity,
): string[] => {
  const directSources = normalizeCandidateSources(analysis.debug?.candidateSources?.[item.id]);
  if (directSources.length > 0) {
    return directSources;
  }

  return normalizeCandidateSources(
    analysis.debug?.candidateProvenance?.[item.id]?.map((signalSource) => signalSource.kind),
  );
};

const createAlternativeCard = (
  requestId: string | null,
  item: AnnotationAlternative,
): GroupedCard => ({
  category: 'alternatives',
  requestId,
  label: categoryLabel('alternatives'),
  sourceItem: item,
  id: item.id,
  title: item.title,
  summary: item.summary,
  actionUrl: item.url,
});

const createRelationCard = (requestId: string | null, item: AnnotationRelation): GroupedCard => ({
  category: 'graphRelations',
  requestId,
  label: categoryLabel('graphRelations'),
  sourceItem: item,
  id: item.id,
  title: `${item.from} → ${item.to}`,
  summary: item.type,
  actionUrl: toDefaultActionUrl(`${item.from} ${item.type} ${item.to}`),
});

const createBridgeCard = (
  requestId: string | null,
  item: AnnotationBridgeSuggestion,
): GroupedCard => ({
  category: 'bridgeSuggestions',
  requestId,
  label: categoryLabel('bridgeSuggestions'),
  sourceItem: item,
  id: item.id,
  title: item.title,
  summary: item.reason,
  actionUrl: toDefaultActionUrl(item.title),
});

const createMemoryCard = (
  requestId: string | null,
  item: AnnotationMemoryRecall,
): GroupedCard => ({
  category: 'memoryRecall',
  requestId,
  label: categoryLabel('memoryRecall'),
  sourceItem: item,
  id: item.id,
  title: item.label,
  summary: item.snippet,
  actionUrl: toDefaultActionUrl(item.label),
});

const createSearchLinkCard = (
  requestId: string | null,
  item: AnnotationSearchLink,
): GroupedCard => ({
  category: 'searchLinks',
  requestId,
  label: categoryLabel('searchLinks'),
  sourceItem: item,
  id: item.id,
  title: item.title,
  summary: item.url,
  actionUrl: item.url,
});

const caseInsensitiveEquals = (left: string, right: string): boolean =>
  left.trim().localeCompare(right.trim(), undefined, { sensitivity: 'accent' }) === 0;

const sortAnchors = (entities: AnnotationEntity[]): AnnotationEntity[] =>
  [...entities]
    .map((entity, index) => ({ entity, index }))
    .sort((left, right) => right.entity.score - left.entity.score || left.index - right.index)
    .map(({ entity }) => entity);

const extractSearchLinkEntityId = (id: string): string | null =>
  id.startsWith('search:') ? id.slice('search:'.length) : null;

export const buildOverviewSections = (
  analysis: BrowserAnnotationResponse,
): OverviewSection[] =>
  [
    {
      key: 'pageEntities' as const,
      title: 'Page Entities',
      items: analysis.pageEntities.map((item) => ({
          ...createEntityCard(analysis.metadata?.requestId ?? null, item),
          reasonCodes: getEntityReasonCodes(analysis, item),
          candidateSources: getEntityCandidateSources(analysis, item),
        })),
    },
    {
      key: 'alternatives' as const,
      title: 'Alternatives',
      items: analysis.alternatives.map((item) =>
        createAlternativeCard(analysis.metadata?.requestId ?? null, item),
      ),
    },
    {
      key: 'graphRelations' as const,
      title: 'Graph Relations',
      items: analysis.graphRelations.map((item) =>
        createRelationCard(analysis.metadata?.requestId ?? null, item),
      ),
    },
    {
      key: 'bridgeSuggestions' as const,
      title: 'Bridge Suggestions',
      items: analysis.bridgeSuggestions.map((item) =>
        createBridgeCard(analysis.metadata?.requestId ?? null, item),
      ),
    },
    {
      key: 'memoryRecall' as const,
      title: 'Memory Recall',
      items: analysis.memoryRecall.map((item) =>
        createMemoryCard(analysis.metadata?.requestId ?? null, item),
      ),
    },
    {
      key: 'searchLinks' as const,
      title: 'Search Links',
      items: analysis.searchLinks.map((item) =>
        createSearchLinkCard(analysis.metadata?.requestId ?? null, item),
      ),
    },
  ].filter((section) => section.items.length > 0);

export const flattenGroupedCards = (groupedView: GroupedView): GroupedCard[] => [
  ...groupedView.anchors.flatMap((section) => section.items),
  ...groupedView.moreToExplore.entities,
  ...groupedView.moreToExplore.alternatives,
  ...groupedView.moreToExplore.bridgeSuggestions,
  ...groupedView.moreToExplore.graphRelations,
  ...groupedView.moreToExplore.searchLinks,
  ...groupedView.moreToExplore.memoryRecall,
];

export const groupAnalysisCards = (
  analysis: BrowserAnnotationResponse,
  config: GroupingConfig = DEFAULT_GROUPING_CONFIG,
): GroupedView => {
  const requestId = analysis.metadata?.requestId ?? null;
  const sortedEntities = sortAnchors(analysis.pageEntities);
  const anchorEntities = sortedEntities
    .filter((entity) => entity.score >= config.anchorScoreFloor)
    .slice(0, config.maxAnchors);
  const anchorIds = new Set(anchorEntities.map((entity) => entity.id));
  const anchorSections: GroupedSection[] = anchorEntities.map((entity) => ({
    anchorEntity: {
      ...createEntityCard(requestId, entity),
      reasonCodes: getEntityReasonCodes(analysis, entity),
      candidateSources: getEntityCandidateSources(analysis, entity),
    },
    items: [
      {
        ...createEntityCard(requestId, entity),
        reasonCodes: getEntityReasonCodes(analysis, entity),
        candidateSources: getEntityCandidateSources(analysis, entity),
      },
    ],
  }));
  const anchorById = new Map(anchorSections.map((section) => [section.anchorEntity.id, section] as const));
  const singleAnchorSection = anchorSections.length === 1 ? anchorSections[0] : null;

  const moreToExplore: GroupedView['moreToExplore'] = {
    entities: analysis.pageEntities
      .filter((entity) => !anchorIds.has(entity.id))
      .map((entity) => ({
        ...createEntityCard(requestId, entity),
        reasonCodes: getEntityReasonCodes(analysis, entity),
        candidateSources: getEntityCandidateSources(analysis, entity),
      })),
    alternatives: [],
    bridgeSuggestions: analysis.bridgeSuggestions.map((item) => createBridgeCard(requestId, item)),
    graphRelations: [],
    searchLinks: [],
    memoryRecall: [],
  };

  for (const relation of analysis.graphRelations) {
    const matchedAnchor = anchorSections.find((section) =>
      caseInsensitiveEquals(relation.from, section.anchorEntity.title),
    );
    const card = createRelationCard(requestId, relation);
    if (matchedAnchor) {
      matchedAnchor.items.push(card);
    } else {
      moreToExplore.graphRelations.push(card);
    }
  }

  for (const link of analysis.searchLinks) {
    const entityId = extractSearchLinkEntityId(link.id);
    const card = createSearchLinkCard(requestId, link);
    if (entityId && anchorById.has(entityId)) {
      anchorById.get(entityId)?.items.push(card);
    } else {
      moreToExplore.searchLinks.push(card);
    }
  }

  for (const alternative of analysis.alternatives) {
    const card = createAlternativeCard(requestId, alternative);
    if (singleAnchorSection) {
      singleAnchorSection.items.push(card);
    } else {
      moreToExplore.alternatives.push(card);
    }
  }

  for (const memory of analysis.memoryRecall) {
    const card = createMemoryCard(requestId, memory);
    if (singleAnchorSection) {
      singleAnchorSection.items.push(card);
    } else {
      moreToExplore.memoryRecall.push(card);
    }
  }

  return {
    anchors: anchorSections,
    moreToExplore,
  };
};
