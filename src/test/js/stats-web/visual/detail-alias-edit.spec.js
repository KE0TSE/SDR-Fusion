'use strict';

const { test, expect } = require('@playwright/test');
const { installSiteStyleApplication, systemKey, groupKey, radioKey } = require('./fixtures/site-style-app.cjs');
const { expectNoHorizontalOverflow } = require('./fixtures/metric-geometry.cjs');

async function openDetail(page, radio, { authenticated = true, allowed = true, stale = false, subscriber = false } = {}) {
  const type = radio ? 'radio' : 'talkgroup';
  const value = radio ? 30914 : 1201;
  const matcher = { type, protocol: 'p25', variant: 'phase_1', value };
  const writes = [];
  let alias = radio ? null : { alias_list_id: 1, alias_id: 101, name: 'Fire Dispatch', matcher };
  const key = radio ? radioKey : groupKey;
  await installSiteStyleApplication(page, radio ? 'dark' : 'light', undefined, {
    decorateResponse(data, path) {
      if (path === '/api/v1/auth/session') return { ...data, authenticated,
        capabilities: { ...data.capabilities, 'admin-aliases': allowed, 'direct-listen': true, 'call-audio': true } };
      if (subscriber && path.endsWith('/' + key)) return { ...data, alias_name: null,
        canonical_identity: { wacn: 1, system_id: 1, subscriber_id: value },
        observed_working_id: 501, alias_edit: { alias_list_id: 1 } };
      if (path.endsWith('/' + key)) return { ...data, alias_name: alias?.name || 'Engine Fleet',
        alias_edit: alias ? { alias_list_id: 1, alias_id: 101 } : { alias_list_id: 1, local_id: value } };
      if (path === '/api/v1/admin/aliases/options') return { ...data, scan_lists: [], streams: [],
        matchers: [{ type, protocol: 'p25', variant: 'phase_1', label: radio ? 'Radio' : 'Talkgroup',
          fields: ['value'], minimum: 1, maximum: radio ? 16777215 : 65535 },
          { type: 'p25_subscriber_identity', label: 'P25 Subscriber Identity',
            fields: ['home_wacn', 'home_system_id', 'subscriber_id'], subscriber_id_minimum: 1,
            subscriber_id_maximum: 16777212 }] };
      return data;
    }
  });
  await page.route(/\/api\/v1\/admin\/aliases(\/101)?$/, route => {
    const request = route.request();
    if (request.method() === 'GET') return route.fulfill({ json: { data: { edit_revision: 'v1',
      alias: stale ? { ...alias, matcher: { type: 'talkgroup_range' } } : alias } } });
    writes.push({ method: request.method(), ...request.postDataJSON() });
    alias = { alias_id: 101, ...request.postDataJSON().alias };
    return route.fulfill({ json: { data: { revision: 2, alias_list_id: 1, alias_ids: [101] } } });
  });
  await page.goto('/app.html?' + new URLSearchParams({ view: radio ? 'radio' : 'group-identity',
    radio_system_key: systemKey, identity_key: key, tab: 'info' }));
  if (!subscriber) await expect(page.locator('.page-title')).toContainText(alias?.name || 'Engine Fleet');
  return { writes, matcher };
}

for (const radio of [false, true]) {
  test(radio ? 'Radio range opens an exact Add dialog on a phone' : 'Talkgroup pencil edits in place', async ({ page }, testInfo) => {
    await page.setViewportSize(radio ? { width: 390, height: 844 } : { width: 1280, height: 900 });
    const { writes, matcher } = await openDetail(page, radio);
    const url = page.url();
    const button = page.getByRole('button', { name: radio ? 'Add radio alias' : 'Edit talkgroup alias' });
    await expect(button).toBeVisible();
    await expectNoHorizontalOverflow(page);
    await page.screenshot({ path: testInfo.outputPath('detail.png') });
    if (!radio) {
      await page.setViewportSize({ width: 360, height: 800 });
      await expect(page.locator('.page-header [data-direct-listen-action]')).toBeVisible();
      await expectNoHorizontalOverflow(page);
      await page.screenshot({ path: testInfo.outputPath('phone.png'), animations: 'disabled' });
      await page.setViewportSize({ width: 1280, height: 900 });
    }
    await button.click();
    const dialog = page.getByRole('dialog');
    const name = dialog.getByRole('textbox', { name: /^Alias name/ });
    await expect(name).toHaveValue(radio ? '' : 'Fire Dispatch');
    await dialog.getByRole('tab', { name: 'Identifier' }).click();
    await expect(dialog.locator('[name="matcher-value"]')).toHaveValue(String(matcher.value));
    await page.screenshot({ path: testInfo.outputPath('editor.png') });
    await dialog.getByRole('tab', { name: 'Basics' }).click();
    const updated = radio ? 'Engine 4' : 'County Dispatch';
    await name.fill(updated);
    await dialog.getByRole('button', { name: radio ? 'Create Alias' : 'Save Changes' }).click();
    await expect(dialog).toHaveCount(0);
    await expect(page.locator('.page-title')).toContainText(updated);
    await expect(page.getByRole('button', { name: 'Edit ' + matcher.type + ' alias' })).toBeVisible();
    await expect(page).toHaveURL(url);
    expect(writes).toHaveLength(1);
    expect(writes[0]).toMatchObject({ method: radio ? 'POST' : 'PUT', alias: { name: updated, matcher } });
  });
}

test('Add uses the permanent P25 subscriber instead of a temporary working ID', async ({ page }) => {
  await openDetail(page, true, { subscriber: true });
  await page.getByRole('button', { name: 'Add radio alias' }).click();
  const dialog = page.getByRole('dialog');
  await dialog.getByRole('tab', { name: 'Identifier' }).click();
  await expect(dialog.locator('[name="matcherType"]')).toHaveValue('p25_subscriber_identity');
  await expect(dialog.locator('[name="matcher-subscriberId"]')).toHaveValue('30914');
  await dialog.getByRole('button', { name: 'Cancel' }).click();
  await expect(page.getByRole('button', { name: 'Add radio alias' })).toBeFocused();
});

for (const authenticated of [true, false]) {
  test('Detail actions hidden ' + (authenticated ? 'without permission' : 'when signed out'), async ({ page }) => {
    await openDetail(page, !authenticated, { authenticated, allowed: !authenticated });
    await expect(page.locator('[data-detail-alias]')).toHaveCount(0);
  });
}

test('An exact match changed to a range cannot be edited from a stale detail page', async ({ page }) => {
  const { writes } = await openDetail(page, false, { stale: true });
  await page.getByRole('button', { name: 'Edit talkgroup alias' }).click();
  await expect(page.getByRole('dialog')).toContainText('The alias has changed');
  await expect(page.getByRole('button', { name: 'Save Changes' })).toHaveCount(0);
  expect(writes).toHaveLength(0);
});
