import { defineContentScript } from 'wxt/utils/define-content-script';
import { extractPageContext } from '../src/content/extractPageContext';
import type {
  ContentScriptMessage,
  ContentScriptResponse,
} from '../src/shared/contracts/internalMessaging';

const isContentScriptMessage = (value: unknown): value is ContentScriptMessage =>
  typeof value === 'object' && value !== null && (value as { type?: unknown }).type === 'EXTRACT_PAGE_CONTEXT';

export default defineContentScript({
  matches: ['http://*/*', 'https://*/*'],
  runAt: 'document_idle',
  main() {
    chrome.runtime.onMessage.addListener((
      message: unknown,
      _sender: chrome.runtime.MessageSender,
      sendResponse: (response: ContentScriptResponse) => void,
    ) => {
      if (!isContentScriptMessage(message)) {
        return false;
      }

      sendResponse(extractPageContext(message.caps));
      return false;
    });
  },
});
