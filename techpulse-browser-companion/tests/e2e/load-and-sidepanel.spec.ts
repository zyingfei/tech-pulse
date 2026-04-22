import { expect, test } from '@playwright/test';
import { launchExtensionRuntime, openSidepanelPage } from './helpers/runtime';

test('loads the extension service worker and sidepanel shell', async () => {
  const runtime = await launchExtensionRuntime();

  try {
    expect(runtime.extensionId).toMatch(/^[a-p]{32}$/);

    const sidepanelPage = await openSidepanelPage(runtime.context, runtime.extensionId);

    await expect(
      sidepanelPage.getByRole('heading', { name: 'TechPulse Browser Companion' }),
    ).toBeVisible();
    await expect(
      sidepanelPage.getByRole('button', { name: 'Analyze this page' }),
    ).toBeVisible();
    await expect(sidepanelPage.getByText('React', { exact: true })).toHaveCount(0);
  } finally {
    await runtime.close();
  }
});
