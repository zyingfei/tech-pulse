import {
  DEFAULT_EXTRACTION_CAPS,
  extractPageSnapshot,
  type ExtractionCaps,
} from './extractPageSnapshot';
import {
  DEFAULT_READABILITY_PROBE_RESULT,
  readabilityProbe,
  type ReadabilityProbeResult,
} from './readabilityProbe';

export interface ExtractPageContextResult {
  snapshot: ReturnType<typeof extractPageSnapshot>;
  readabilityProbe: ReadabilityProbeResult;
}

export const extractPageContext = (
  caps: Partial<ExtractionCaps> = DEFAULT_EXTRACTION_CAPS,
): ExtractPageContextResult => ({
  snapshot: extractPageSnapshot(caps),
  readabilityProbe:
    typeof document === 'undefined'
      ? DEFAULT_READABILITY_PROBE_RESULT
      : readabilityProbe(document),
});
