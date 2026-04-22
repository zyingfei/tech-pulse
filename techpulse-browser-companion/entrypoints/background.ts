import { defineBackground } from 'wxt/utils/define-background';
import { createBackendClient } from '../src/background/backendClient';
import { createConfigClient } from '../src/background/configClient';
import { createEventQueue } from '../src/background/eventQueue';
import { createSessionIdentityManager } from '../src/background/sessionIdentity';
import { createTabAnalysisCoordinator } from '../src/background/tabAnalysisCoordinator';
import { isFeatureEnabled } from '../src/shared/utils/environment';
import { createStorageProvider } from '../src/shared/storage/extensionStorage';
import type { BrowserEventEnvelope } from '../src/shared/contracts/events';
import type { BrowserEventType } from '../src/shared/contracts/events';
import type { AnalyzeFlowResult } from '../src/background/tabAnalysisCoordinator';

type AnalyzeMessage = { type: 'ANALYZE_ACTIVE_PAGE' };
type SessionMessage = { type: 'GET_SESSION_CONTEXT' };
type PingMessage = {
  type: 'TP_E2E_PING';
  nonce?: string;
};
type TrackMessage = {
  type: 'TRACK_EVENT';
  event: BrowserEventEnvelope;
};
type DwellMessage = {
  type: 'TRACK_DWELL';
  event: BrowserEventEnvelope;
};

type SidepanelMessage = AnalyzeMessage | SessionMessage | PingMessage | TrackMessage | DwellMessage;
type E2eGlobals = typeof globalThis & {
  __techpulseE2E?: {
    analyzeTab(tabId: number): Promise<AnalyzeFlowResult>;
  };
};

export default defineBackground(() => {
  const storage = createStorageProvider(chrome.storage.local);
  const configClient = createConfigClient();
  const sessionIdentity = createSessionIdentityManager();
  const backendClient = createBackendClient(async () => configClient.getConfig());
  const eventQueue = createEventQueue(backendClient);
  const coordinator = createTabAnalysisCoordinator({
    backendClient,
    configClient,
    sessionManager: sessionIdentity,
    eventQueue,
  });

  if (import.meta.env.WXT_PUBLIC_TECHPULSE_E2E === '1') {
    (globalThis as E2eGlobals).__techpulseE2E = {
      analyzeTab: async (tabId: number) => await coordinator.analyze(tabId),
    };
  }

  const getActiveTabId = async (): Promise<number | null> => {
    const activeTabs = await chrome.tabs.query({ active: true, currentWindow: true });
    return activeTabs?.[0]?.id ?? null;
  };

  chrome.runtime.onInstalled.addListener(() => {
    void chrome.sidePanel.setPanelBehavior({ openPanelOnActionClick: true }).catch(() => undefined);
  });

  const isSidepanelMessage = (message: unknown): message is SidepanelMessage =>
    typeof message === 'object' && message !== null && typeof (message as { type?: unknown }).type === 'string';

  chrome.runtime.onMessage.addListener((
    message: unknown,
    sender: chrome.runtime.MessageSender,
    sendResponse: (response: unknown) => void,
) => {
    if (!isSidepanelMessage(message)) {
      return false;
    }

    if (message.type === 'TP_E2E_PING') {
      sendResponse({
        ok: true,
        type: 'TP_E2E_PONG',
        nonce: message.nonce ?? null,
        senderUrl: sender.url ?? null,
        tabId: sender.tab?.id ?? null,
        documentId: sender.documentId ?? null,
        documentLifecycle:
          (sender as chrome.runtime.MessageSender & { documentLifecycle?: string }).documentLifecycle ?? null,
      });
      return false;
    }

    if (message.type === 'ANALYZE_ACTIVE_PAGE') {
      void (async () => {
        const tabId = await getActiveTabId();
        if (!tabId) {
          sendResponse({ status: 'error', reason: 'No active tab found.' });
          return;
        }
        const result = await coordinator.analyze(tabId);
        sendResponse(result);
      })();
      return true;
    }

    if (message.type === 'GET_SESSION_CONTEXT') {
      void (async () => {
        const identity = await sessionIdentity.getSessionIdentity();
        sendResponse({ status: 'ok', identity });
      })();
      return true;
    }

    if (message.type === 'TRACK_EVENT' || message.type === 'TRACK_DWELL') {
      const event = message.event;
      void (async () => {
        const targetTabId = event.tabId ?? ((await getActiveTabId()) ?? 0);
        await coordinator.emitEvent(
          {
            ...event,
            type: event.type as BrowserEventType,
            tabId: event.tabId ?? targetTabId,
          },
          targetTabId,
        );
        sendResponse({ status: 'ok' });
      })();
      return true;
    }

    sendResponse({ status: 'error', reason: 'Unknown message.' });
    return;
  });

  chrome.alarms.onAlarm.addListener((alarm) => {
    if (alarm.name === 'techpulse_events_flush') {
      void eventQueue.flushNow();
    }
  });

  chrome.runtime.onStartup.addListener(() => {
    void eventQueue.loadPersisted();
    void configClient.refreshConfig();
  });

  void eventQueue.loadPersisted();
  void configClient.refreshConfig();
  eventQueue.startPeriodicFlush(60_000);

  return {
    storage,
    analyticsDebugEnabled: isFeatureEnabled('TECHPULSE_BROWSER_DEBUG'),
  };
});
