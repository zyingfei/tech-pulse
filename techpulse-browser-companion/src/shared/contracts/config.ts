export interface ExtractionDefaults {
  visibleTextMaxChars: number;
  selectedTextMaxChars: number;
  headingsMaxCount: number;
  linksMaxCount: number;
}

export interface PageShapeThresholds {
  articleLengthMin: number;
  articleLengthCoherent: number;
  minLinksForIndex: number;
  maxTextPerLinkRatio: number;
}

export interface GroupingConfig {
  maxAnchors: number;
  anchorScoreFloor: number;
  groupedByDefault: boolean;
}

export interface SanityFilterConfig {
  enabled: boolean;
  minTopEntityScore: number;
  minResultDiversity: number;
}

export interface BrowserConfig {
  backendBaseUrl: string;
  backendHostPatterns: string[];
  userExcludedDomains: string[];
  extractionDefaults: ExtractionDefaults;
  pageShape: PageShapeThresholds;
  grouping: GroupingConfig;
  sanityFilter: SanityFilterConfig;
  features: {
    debug: boolean;
    pageShapeGuard: boolean;
    groupedTab: boolean;
    sanityFilter: boolean;
  };
}

export type BrowserConfigResponse = Partial<BrowserConfig>;

export const DEFAULT_EXTRACTION_DEFAULTS: ExtractionDefaults = {
  visibleTextMaxChars: 40_000,
  selectedTextMaxChars: 5_000,
  headingsMaxCount: 50,
  linksMaxCount: 100,
};

export const DEFAULT_PAGE_SHAPE_THRESHOLDS: PageShapeThresholds = {
  articleLengthMin: 1_000,
  articleLengthCoherent: 200,
  minLinksForIndex: 30,
  maxTextPerLinkRatio: 60,
};

export const DEFAULT_GROUPING_CONFIG: GroupingConfig = {
  maxAnchors: 3,
  anchorScoreFloor: 0.5,
  groupedByDefault: false,
};

export const DEFAULT_SANITY_FILTER_CONFIG: SanityFilterConfig = {
  enabled: true,
  minTopEntityScore: 0.4,
  minResultDiversity: 2,
};

export const DEFAULT_BROWSER_CONFIG: BrowserConfig = {
  backendBaseUrl: 'https://api.techpulse.example',
  backendHostPatterns: ['https://api.techpulse.example'],
  userExcludedDomains: [],
  extractionDefaults: DEFAULT_EXTRACTION_DEFAULTS,
  pageShape: DEFAULT_PAGE_SHAPE_THRESHOLDS,
  grouping: DEFAULT_GROUPING_CONFIG,
  sanityFilter: DEFAULT_SANITY_FILTER_CONFIG,
  features: {
    debug: false,
    pageShapeGuard: true,
    groupedTab: true,
    sanityFilter: true,
  },
};
