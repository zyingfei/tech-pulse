import { expect, test } from '@playwright/test';
import { launchExtensionRuntime, openSidepanelPage } from './helpers/runtime';

interface PingResponse {
  status: 'resolved' | 'rejected';
  error?: string;
  response?: {
    ok: boolean;
    type: string;
    nonce: string | null;
    senderUrl: string | null;
    tabId: number | null;
    documentId: string | null;
    documentLifecycle: string | null;
  };
}

interface ContextSnapshot {
  contextType?: string;
  documentUrl?: string | null;
  tabId?: number | null;
  frameId?: number | null;
}

test('tab-hosted sidepanel page is a TAB context and TP_E2E_PING resolves', async () => {
  const runtime = await launchExtensionRuntime();

  try {
    const sidepanelPage = await openSidepanelPage(runtime.context, runtime.extensionId);
    const serviceWorker =
      runtime.context.serviceWorkers()[0] ?? await runtime.context.waitForEvent('serviceworker');

    await sidepanelPage.bringToFront();
    await sidepanelPage.locator('body').click();

    const nonce = `ping-${Date.now()}`;
    const pong = (await sidepanelPage.evaluate(async ({ nonce: nonceValue }) => {
      try {
        const response = await Promise.race([
          chrome.runtime.sendMessage({ type: 'TP_E2E_PING', nonce: nonceValue }),
          new Promise((_, reject) => {
            setTimeout(() => reject(new Error('TP_E2E_PING timed out after 3000ms')), 3_000);
          }),
        ]);
        return {
          status: 'resolved',
          response,
        };
      } catch (error) {
        return {
          status: 'rejected',
          error: error instanceof Error ? error.message : String(error),
        };
      }
    }, {
      nonce,
    })) as PingResponse;

    const contexts = (await serviceWorker.evaluate(async () => {
      const runtimeApi = chrome.runtime as typeof chrome.runtime & {
        getContexts?: (filter: object) => Promise<Array<Record<string, unknown>>>;
      };
      if (!runtimeApi.getContexts) {
        return [];
      }
      const extensionContexts = await runtimeApi.getContexts({});
      return extensionContexts.map((context) => ({
        contextType: typeof context.contextType === 'string' ? context.contextType : undefined,
        documentUrl:
          typeof context.documentUrl === 'string' ? context.documentUrl : null,
        tabId: typeof context.tabId === 'number' ? context.tabId : null,
        frameId: typeof context.frameId === 'number' ? context.frameId : null,
      }));
    })) as ContextSnapshot[];

    expect(contexts).toEqual(
      expect.arrayContaining([
        expect.objectContaining({
          contextType: 'TAB',
          documentUrl: expect.stringContaining('/sidepanel.html'),
        }),
      ]),
    );
    expect(pong).toMatchObject({
      status: 'resolved',
      response: {
        ok: true,
        type: 'TP_E2E_PONG',
        nonce,
      },
    });
  } finally {
    await runtime.close();
  }
});
