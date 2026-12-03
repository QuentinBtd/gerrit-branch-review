// Copyright (C) 2026 The branch-review Authors
// SPDX-License-Identifier: Apache-2.0

// Browser check of the "Change target branch" change action on an open Change, run inside the
// pinned Playwright image by integration/blackbox.py: signed in as admin, the action opens Gerrit's
// own dialog, the autocomplete suggests only the branches the server accepts (not the source
// branch), and confirming moves the Change and reloads it.
// Exits non-zero with a message on the first failed expectation.
//
// Usage: node retarget.mjs BASE_URL PROJECT CHANGE TARGET PLAYWRIGHT_VERSION
import { createRequire } from 'node:module';
import { chromium } from 'playwright-core';

const [base, project, change, target, expectedVersion] = process.argv.slice(2);
const { version } = createRequire(import.meta.url)('playwright-core/package.json');
if (version !== expectedVersion) {
  console.error(`playwright-core ${version} does not match the image ${expectedVersion}`);
  process.exit(1);
}

const browser = await chromium.launch();
try {
  const page = await browser.newPage();
  // Development sign-in; its redirect goes to the canonical URL, unreachable from here.
  await page.goto(`${base}/login/?user_name=admin`).catch(() => {});
  await page.goto(`${base}/c/${project}/+/${change}`);

  // The candidate list is held back: the field stays disabled until it arrives, then has focus.
  let release;
  const held = new Promise((r) => (release = r));
  await page.route(/branch-review~change-target$/, async (route) => {
    if (route.request().method() === 'GET') await held;
    await route.continue();
  });
  await page.locator('gr-change-actions #moreActions').click();
  // 3.12 also renders a hidden link with the same text in the menu.
  await page.getByText('Change target branch', { exact: true }).filter({ visible: true }).click();
  const dialog = page.locator('dialog.branch-review-dialog');
  await dialog.waitFor({ timeout: 15_000 });
  const confirm = dialog.locator('gr-button#confirm');
  if (!(await confirm.evaluate((b) => b.disabled))) throw new Error('confirm enabled while empty');

  const box = dialog.locator('gr-autocomplete');
  if (!(await box.evaluate((b) => b.disabled))) throw new Error('field enabled before the list');
  release();
  await page.waitForFunction(
    () => document.querySelector('dialog.branch-review-dialog gr-autocomplete')?.matches(':focus-within'),
    null,
    { timeout: 15_000 },
  );

  // "re" matches both the target and the source branch (feature/x): only the target is offered.
  const input = dialog.getByRole('textbox', { name: 'New target branch' });
  await page.keyboard.type('re');
  const options = dialog.locator('gr-autocomplete-dropdown li.autocompleteOption');
  await options.first().waitFor({ timeout: 15_000 });
  const offered = (await options.allTextContents()).map((t) => t.trim());
  if (JSON.stringify(offered) !== JSON.stringify([target])) {
    throw new Error(`suggestions were ${JSON.stringify(offered)}`);
  }
  // The list opens under the field, not beside it.
  const field = await input.boundingBox();
  const list = await options.first().boundingBox();
  if (list.y < field.y + field.height - 1 || Math.abs(list.x - field.x) > 40) {
    throw new Error(`suggestions at ${JSON.stringify(list)}, field at ${JSON.stringify(field)}`);
  }

  await page.keyboard.press('Enter');
  await confirm.click();
  await page.getByText(`Target changed to ${target}`).first().waitFor({ timeout: 30_000 });
  await dialog.waitFor({ state: 'detached', timeout: 15_000 });
  // The open page reloads and shows the new destination.
  await page.locator('gr-change-metadata').getByText(target, { exact: true }).first()
    .waitFor({ timeout: 30_000 });

  const res = await page.request.get(`${base}/changes/${encodeURIComponent(project)}~${change}`);
  const info = JSON.parse((await res.text()).replace(/^\)\]\}'/, ''));
  if (info.branch !== target) throw new Error(`the Change targets ${info.branch}`);
} finally {
  await browser.close();
}
