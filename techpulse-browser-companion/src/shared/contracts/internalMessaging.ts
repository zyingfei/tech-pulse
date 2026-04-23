import type { ExtractionCaps } from '../../content/extractPageSnapshot';
import type { ExtractPageContextResult } from '../../content/extractPageContext';

export interface ExtractPageContextMessage {
  type: 'EXTRACT_PAGE_CONTEXT';
  caps: ExtractionCaps;
}

export type ContentScriptMessage = ExtractPageContextMessage;

export type ContentScriptResponse = ExtractPageContextResult;
