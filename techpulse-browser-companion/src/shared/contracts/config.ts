export interface ExtractionDefaults {
  visibleTextMaxChars: number;
  selectedTextMaxChars: number;
  headingsMaxCount: number;
  linksMaxCount: number;
}

export interface BrowserConfig {
  backendBaseUrl: string;
  backendHostPatterns: string[];
  userExcludedDomains: string[];
  extractionDefaults: ExtractionDefaults;
  features: {
    debug: boolean;
  };
}

export const DEFAULT_EXTRACTION_DEFAULTS: ExtractionDefaults = {
  visibleTextMaxChars: 40_000,
  selectedTextMaxChars: 5_000,
  headingsMaxCount: 50,
  linksMaxCount: 100,
};

export const DEFAULT_BROWSER_CONFIG: BrowserConfig = {
  backendBaseUrl: 'https://api.techpulse.example',
  backendHostPatterns: ['https://api.techpulse.example'],
  userExcludedDomains: [],
  extractionDefaults: DEFAULT_EXTRACTION_DEFAULTS,
  features: {
    debug: false,
  },
};
