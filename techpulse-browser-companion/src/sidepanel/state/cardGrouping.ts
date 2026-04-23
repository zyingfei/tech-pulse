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

const createCard = (
  category: CardCategory,
  requestId: string | null,
  item: SourceItem,
): GroupedCard => ({
  category,
  requestId,
  label: categoryLabel(category),
  sourceItem: item,
  ...(category === 'pageEntities'
    ? {
        id: item.id,
        title: item.label,
        description: item.description,
        actionUrl: toDefaultActionUrl(item.label),
      }
    : {}),
  ...(category === 'alternatives'
    ? {
        id: item.id,
        title: item.title,
        summary: item.summary,
        actionUrl: item.url,
      }
    : {}),
  ...(category === 'graphRelations'
    ? {
        id: item.id,
        title: `${item.from} → ${item.to}`,
        summary: item.type,
        actionUrl: toDefaultActionUrl(`${item.from} ${item.type} ${item.to}`),
      }
    : {}),
  ...(category === 'bridgeSuggestions'
    ? {
        id: item.id,
        title: item.title,
        summary: item.reason,
        actionUrl: toDefaultActionUrl(item.title),
      }
    : {}),
  ...(category === 'memoryRecall'
    ? {
        id: item.id,
        title: item.label,
        summary: item.snippet,
        actionUrl: toDefaultActionUrl(item.label),
      }
    : {}),
  ...(category === 'searchLinks'
    ? {
        id: item.id,
        title: item.title,
        summary: item.url,
        actionUrl: item.url,
      }
    : {}),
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
): OverviewSection[] => {
  const requestId = analysis.metadata?.requestId ?? null;
  return [
    {
      key: 'pageEntities',
      title: 'Page Entities',
      items: analysis.pageEntities.map((item) => createCard('pageEntities', requestId, item)),
    },
    {
      key: 'alternatives',
      title: 'Alternatives',
      items: analysis.alternatives.map((item) => createCard('alternatives', requestId, item)),
    },
    {
      key: 'graphRelations',
      title: 'Graph Relations',
      items: analysis.graphRelations.map((item) => createCard('graphRelations', requestId, item)),
    },
    {
      key: 'bridgeSuggestions',
      title: 'Bridge Suggestions',
      items: analysis.bridgeSuggestions.map((item) =>
        createCard('bridgeSuggestions', requestId, item)
      ),
    },
    {
      key: 'memoryRecall',
      title: 'Memory Recall',
      items: analysis.memoryRecall.map((item) => createCard('memoryRecall', requestId, item)),
    },
    {
      key: 'searchLinks',
      title: 'Search Links',
      items: analysis.searchLinks.map((item) => createCard('searchLinks', requestId, item)),
    },
  ].filter((section) => section.items.length > 0);
};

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
  const anchorSections = anchorEntities.map((entity) => ({
    anchorEntity: createCard('pageEntities', requestId, entity),
    items: [createCard('pageEntities', requestId, entity)],
  }));
  const anchorById = new Map(anchorSections.map((section) => [section.anchorEntity.id, section] as const));
  const singleAnchorSection = anchorSections.length === 1 ? anchorSections[0] : null;

  const moreToExplore: GroupedView['moreToExplore'] = {
    entities: analysis.pageEntities
      .filter((entity) => !anchorIds.has(entity.id))
      .map((entity) => createCard('pageEntities', requestId, entity)),
    alternatives: [],
    bridgeSuggestions: analysis.bridgeSuggestions.map((item) =>
      createCard('bridgeSuggestions', requestId, item)
    ),
    graphRelations: [],
    searchLinks: [],
    memoryRecall: [],
  };

  for (const relation of analysis.graphRelations) {
    const matchedAnchor = anchorSections.find((section) =>
      caseInsensitiveEquals(relation.from, section.anchorEntity.title),
    );
    const card = createCard('graphRelations', requestId, relation);
    if (matchedAnchor) {
      matchedAnchor.items.push(card);
    } else {
      moreToExplore.graphRelations.push(card);
    }
  }

  for (const link of analysis.searchLinks) {
    const entityId = extractSearchLinkEntityId(link.id);
    const card = createCard('searchLinks', requestId, link);
    if (entityId && anchorById.has(entityId)) {
      anchorById.get(entityId)?.items.push(card);
    } else {
      moreToExplore.searchLinks.push(card);
    }
  }

  for (const alternative of analysis.alternatives) {
    const card = createCard('alternatives', requestId, alternative);
    if (singleAnchorSection) {
      singleAnchorSection.items.push(card);
    } else {
      moreToExplore.alternatives.push(card);
    }
  }

  for (const memory of analysis.memoryRecall) {
    const card = createCard('memoryRecall', requestId, memory);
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
