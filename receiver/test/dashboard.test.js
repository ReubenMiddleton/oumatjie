import assert from 'node:assert/strict';
import { afterEach, beforeEach, test } from 'node:test';
import { handle } from '../src/dashboard.js';
import { fixture, NOON, receiver } from './support.js';

const ORIGIN = 'https://problems.example.com';

let server;
beforeEach(async () => { server = await receiver(); });
afterEach(() => server.close());

const page = async () => (await handle(new Request(ORIGIN), server.env, NOON)).text();
const press = (path, phone, origin = ORIGIN) => handle(new Request(ORIGIN + path, {
  method: 'POST', headers: { Origin: origin }, body: new URLSearchParams(phone ? { phone } : {}),
}), server.env, NOON);

async function phoneWithReports() {
  const code = (await (await press('/setup-code')).text()).match(/[2-9A-Z]{5}-[2-9A-Z]{5}/)[0];
  const phone = await (await server.call('POST', '/pair', { body: { code, wording: 1, agreed: '2027-01-10' } })).json();
  for (const name of ['daily-busy', 'problem-crash']) {
    await server.call('PUT', '/reports', { key: phone.key, body: { ...fixture(name), install: phone.install } });
  }
  return phone;
}

test('lists problems, full reports and what needs attention', async () => {
  await phoneWithReports();
  server.env.LATEST_APP = '0.2.0';
  const shown = await page();
  for (const text of [
    'Oumatjie crashed', 'Last report: 2027-01-10', 'The phone is almost full.', 'It runs version 0.1.0, not 0.2.0.',
    'androidx.compose.ui.node.LayoutNode.measure:120',
  ]) assert.ok(shown.includes(text), text);
});

test('shows anything unexpected as text, never as part of the page', async () => {
  await phoneWithReports();
  await server.env.DB.prepare("UPDATE alerts SET detail = '<script>alert(1)</script>'").run();
  assert.ok(!(await page()).includes('<script>'));
});

test('stopping refuses further reports, deleting removes them', async () => {
  const phone = await phoneWithReports();
  assert.equal((await press('/stopped', '1')).status, 303);
  const again = { key: phone.key, body: { ...fixture('daily-busy'), install: phone.install } };
  assert.equal((await server.call('PUT', '/reports', again)).status, 401);
  assert.equal((await server.rows('reports')).length, 2);
  await press('/delete', '1');
  assert.equal((await server.rows('reports')).length, 0);
  assert.ok((await page()).includes('Deleted phone'));
});

test('another website cannot press the buttons', async () => {
  await phoneWithReports();
  assert.equal((await press('/delete', '1', 'https://elsewhere.example')).status, 403);
  assert.equal((await server.rows('reports')).length, 2);
});
