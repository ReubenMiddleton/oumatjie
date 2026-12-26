import assert from 'node:assert/strict';
import { afterEach, before, beforeEach, test } from 'node:test';
import { isAllowedVisitor } from '../src/access.js';
import dashboard, { handle } from '../src/dashboard.js';
import { fixture, NOON, receiver } from './support.js';

const ORIGIN = 'https://problems.example.com';
const ACCESS = { ACCESS_TEAM: 'team', ACCESS_AUD: 'this-app', ACCESS_EMAIL: 'developer@example.com' };
const CLAIMS = {
  iss: 'https://team.cloudflareaccess.com', aud: ['this-app'], email: 'Developer@example.com', exp: NOON / 1000 + 60,
};
const encode = (value) => Buffer.from(typeof value === 'string' ? value : JSON.stringify(value)).toString('base64url');

let keys;
before(async () => {
  const algorithm = { name: 'RSASSA-PKCS1-v1_5', hash: 'SHA-256', modulusLength: 2048, publicExponent: new Uint8Array([1, 0, 1]) };
  keys = await crypto.subtle.generateKey(algorithm, true, ['sign', 'verify']);
});

async function visit({ claims = {}, header = {}, env = ACCESS, tamper = (token) => token } = {}) {
  const signed = `${encode({ alg: 'RS256', kid: 'k1', ...header })}.${encode({ ...CLAIMS, ...claims })}`;
  const signature = await crypto.subtle.sign('RSASSA-PKCS1-v1_5', keys.privateKey, new TextEncoder().encode(signed));
  const token = tamper(`${signed}.${Buffer.from(signature).toString('base64url')}`);
  const jwk = { ...await crypto.subtle.exportKey('jwk', keys.publicKey), kid: 'k1' };
  const request = new Request(ORIGIN, { headers: { 'Cf-Access-Jwt-Assertion': token } });
  return isAllowedVisitor(request, env, NOON, async () => [jwk]);
}

test('lets in only the one person, with a valid pass for this page', async () => {
  assert.equal(await visit(), true);
  assert.equal(await visit({ claims: { email: 'someone@example.com' } }), false);
  assert.equal(await visit({ claims: { email: undefined } }), false);
  assert.equal(await visit({ claims: { aud: ['another-app'] } }), false);
  assert.equal(await visit({ claims: { iss: 'https://other.cloudflareaccess.com' } }), false);
  assert.equal(await visit({ claims: { exp: NOON / 1000 } }), false);
  assert.equal(await visit({ header: { alg: 'none' } }), false);
  assert.equal(await visit({ header: { kid: 'k2' } }), false);
  assert.equal(await visit({ tamper: (token) => `${token.slice(0, -8)}AAAAAAAA` }), false);
  assert.equal(await visit({ env: { ...ACCESS, ACCESS_AUD: '' } }), false);
});

test('shows nothing at all when Access was never set up', async () => {
  assert.equal((await dashboard.fetch(new Request(ORIGIN), {})).status, 403);
});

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
