// Copyright (C) 2026 The branch-review Authors
// SPDX-License-Identifier: Apache-2.0

// Browser check of the "Create source branch" change action on an ordinary open Change, run inside
// the pinned Playwright image by integration/blackbox.py: signed in as admin, the action opens a
// dialog that cannot be confirmed while empty, creates the branch at the current patch set and
// reloads the Change, which then shows its source branch.
// Exits non-zero with a message on the first failed expectation.
//
// Usage: node create.mjs BASE_URL PROJECT CHANGE BRANCH PLAYWRIGHT_VERSION
import { createRequire } from 'node:module';
import { chromium } from 'playwright-core';

const [base, project, change, branch, expectedVersion] = process.argv.slice(2);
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

  await page.locator('gr-change-actions #moreActions').click();
  // 3.12 also renders a hidden link with the same text in the menu.
  await page.getByText('Create source branch', { exact: true }).filter({ visible: true }).click();
  const dialog = page.locator('dialog.branch-review-dialog');
  await dialog.waitFor({ timeout: 15_000 });
  const confirm = dialog.locator('gr-button#confirm');
  if (!(await confirm.evaluate((b) => b.disabled))) throw new Error('confirm enabled while empty');

  await dialog.getByLabel('Branch name').fill(branch);
  await confirm.click();
  await page.getByText(`Created source branch ${branch}`).first().waitFor({ timeout: 30_000 });
  await dialog.waitFor({ state: 'detached', timeout: 15_000 });
  // The open page reloads and shows the branch.
  await page.locator('branch-review-source-branch .value').getByText(branch, { exact: true })
    .waitFor({ timeout: 30_000 });

  const get = async (path) => {
    const res = await page.request.get(`${base}${path}`);
    if (!res.ok()) throw new Error(`${path} answers ${res.status()}`);
    return JSON.parse((await res.text()).replace(/^\)\]\}'/, ''));
  };
  const p = encodeURIComponent(project);
  const info = await get(`/changes/${p}~${change}?o=CURRENT_REVISION`);
  const ref = await get(`/projects/${p}/branches/${encodeURIComponent(`refs/heads/${branch}`)}`);
  if (ref.revision !== info.current_revision) {
    throw new Error(`branch at ${ref.revision}, patch set at ${info.current_revision}`);
  }
} finally {
  await browser.close();
}
