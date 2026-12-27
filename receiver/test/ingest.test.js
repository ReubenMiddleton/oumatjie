import assert from 'node:assert/strict';
import { afterEach, beforeEach, test } from 'node:test';
import ingest from '../src/ingest.js';
import { createSetupCode } from '../src/setup-codes.js';
import { DAY, fixture, receiver } from './support.js';

let server;
beforeEach(async () => { server = await receiver(); });
afterEach(() => server.close());

const agreed = { wording: 1, agreed: '2027-01-10' };

async function setUpPhone() {
  const code = await createSetupCode(server.env.DB, server.clock.now);
  const answer = await server.call('POST', '/pair', { body: { code, ...agreed } });
  assert.equal(answer.status, 200);
  return answer.json();
}

const send = async (phone, name, changes = {}) =>
  (await server.call('PUT', '/reports', { key: phone.key, body: { ...fixture(name), install: phone.install, ...changes } })).status;
const dayAt = () => new Date(server.clock.now).toISOString().slice(0, 10);

test('a setup code works once, however it is typed', async () => {
  const code = await createSetupCode(server.env.DB, server.clock.now);
  const typed = ` ${code.toLowerCase().replace('-', ' ')} `;
  const first = await server.call('POST', '/pair', { body: { code: typed, ...agreed } });
  assert.equal(first.status, 200);
  const { install, key } = await first.json();
  assert.match(install, /^[0-9a-f]{32}$/);
  assert.match(key, /^[\w-]{43}$/);
  assert.equal((await server.call('POST', '/pair', { body: { code: typed, ...agreed } })).status, 403);
});

test('a setup code expires after ten minutes', async () => {
  const code = await createSetupCode(server.env.DB, server.clock.now);
  server.clock.now += 10 * 60_000;
  assert.equal((await server.call('POST', '/pair', { body: { code, ...agreed } })).status, 403);
});

test('five wrong guesses lock the setup code', async () => {
  const code = await createSetupCode(server.env.DB, server.clock.now);
  for (let guess = 0; guess < 5; guess++) {
    assert.equal((await server.call('POST', '/pair', { body: { code: 'AAAAA-AAAAA', ...agreed } })).status, 403);
  }
  assert.equal((await server.call('POST', '/pair', { body: { code, ...agreed } })).status, 403);
});

test('neither the key nor the setup code is stored', async () => {
  const code = await createSetupCode(server.env.DB, server.clock.now);
  assert.ok(!JSON.stringify(await server.rows('setup_codes')).includes(code.replace('-', '')));
  const { key } = await (await server.call('POST', '/pair', { body: { code, ...agreed } })).json();
  assert.ok(!JSON.stringify(await server.rows('phones')).includes(key));
});

test('a problem is stored and emailed without any detail', async () => {
  const phone = await setUpPhone();
  assert.equal(await send(phone, 'problem-crash'), 204);
  assert.equal(server.mailbox.sent.length, 1);
  assert.deepEqual(server.mailbox.sent[0], {
    to: 'developer@example.com',
    from: 'alerts@example.com',
    subject: 'Oumatjie crashed',
    text: 'Oumatjie crashed.\n\nThe problem list on your computer has the details.\n',
  });
});

test('the same problem again that day replaces the report and sends no second email', async () => {
  const phone = await setUpPhone();
  await send(phone, 'problem-crash');
  await send(phone, 'problem-crash', { repeats: 3 });
  const reports = await server.rows('reports');
  assert.equal(reports.length, 1);
  assert.equal(JSON.parse(reports[0].body).repeats, 3);
  assert.equal(server.mailbox.sent.length, 1);
});

test('at most five emails a day, but not being able to start always gets through', async () => {
  const phone = await setUpPhone();
  const plain = ['freeze', 'signed_out', 'sign_in_failing', 'inbox_failing', 'message_failing', 'document_failing'];
  for (const problem of plain) await send(phone, 'problem-inbox-failing', { problem });
  assert.equal(server.mailbox.sent.length, 5);
  await send(phone, 'problem-crash', { problem: 'start_failed' });
  assert.equal(server.mailbox.sent.at(-1).subject, 'URGENT: Oumatjie cannot start');
  assert.equal((await server.rows('alerts')).length, 7);
});

test('a failed email never costs the report, and is tried again every hour', async () => {
  const phone = await setUpPhone();
  server.mailbox.isBroken = true;
  assert.equal(await send(phone, 'problem-crash'), 204);
  await server.hourly();
  server.mailbox.isBroken = false;
  server.clock.now += 3_600_000;
  await server.hourly();
  await server.hourly();
  assert.equal(server.mailbox.sent.length, 1);
});

test('refuses what is not on the list, belongs to another phone, or is from the wrong time', async () => {
  const phone = await setUpPhone();
  assert.equal(await send(phone, 'daily-busy', { subject: 'Hello' }), 400);
  assert.equal(await send(phone, 'daily-busy', { install: 'f'.repeat(32) }), 400);
  assert.equal(await send(phone, 'daily-busy', { day: '2026-12-01' }), 400);
  assert.equal(await send(phone, 'daily-busy', { day: '2027-02-01' }), 400);
  assert.equal((await server.call('PUT', '/reports', { key: phone.key, body: 'not json' })).status, 400);
  assert.equal((await server.call('PUT', '/reports', { key: phone.key, body: 'x'.repeat(8193) })).status, 413);
  assert.equal((await server.rows('reports')).length, 0);
});

test('needs a key this receiver handed out', async () => {
  const phone = await setUpPhone();
  assert.equal(await send({ ...phone, key: 'A'.repeat(43) }, 'daily-busy'), 401);
  assert.equal((await server.call('PUT', '/reports', { body: fixture('daily-busy') })).status, 401);
});

test('a stolen key cannot fill the database', async () => {
  const phone = await setUpPhone();
  const statuses = [];
  for (let line = 1; line <= 41; line++) {
    statuses.push(await send(phone, 'problem-crash', { at: [`com.granify.app.A.b:${line}`] }));
  }
  assert.equal(statuses.filter((status) => status === 204).length, 40);
  assert.equal(statuses.at(-1), 429);
});

test('nothing can be read back', async () => {
  const phone = await setUpPhone();
  for (const path of ['/', '/reports', '/phone', '/pair']) {
    assert.equal((await server.call('GET', path, { key: phone.key })).status, 404);
  }
});

test('deleting leaves only the consent record, and later reports are refused', async () => {
  const phone = await setUpPhone();
  await send(phone, 'daily-busy');
  await send(phone, 'problem-crash');
  assert.equal((await server.call('DELETE', '/phone', { key: phone.key })).status, 204);
  for (const table of ['reports', 'alerts', 'failures']) assert.deepEqual(await server.rows(table), []);
  const [left] = await server.rows('phones');
  assert.deepEqual(
    { install: left.install, wording: left.wording, agreed: left.agreed_on, ended: left.ended_on },
    { install: null, wording: 1, agreed: '2027-01-10', ended: '2027-01-10' },
  );
  assert.equal(await send(phone, 'daily-busy'), 401);
  assert.equal((await server.call('DELETE', '/phone', { key: phone.key })).status, 204);
  assert.equal((await server.call('DELETE', '/phone')).status, 401);
});

test('a report still being handled when everything is deleted is not kept', async () => {
  const phone = await setUpPhone();
  const encode = (text) => new TextEncoder().encode(text);
  const report = JSON.stringify({ ...fixture('problem-crash'), install: phone.install });
  const body = new ReadableStream({
    async start(controller) {
      controller.enqueue(encode(report.slice(0, 50)));
      await server.call('DELETE', '/phone', { key: phone.key });
      controller.enqueue(encode(report.slice(50)));
      controller.close();
    },
  });
  const request = new Request('https://reports.example.com/reports', {
    method: 'PUT', headers: { Authorization: `Bearer ${phone.key}` }, body, duplex: 'half',
  });
  assert.equal((await ingest.fetch(request, server.env)).status, 401);
  for (const table of ['reports', 'alerts', 'failures']) assert.deepEqual(await server.rows(table), []);
  assert.equal(server.mailbox.sent.length, 0);
});

test('a phone that stopped keeps its reports, sends no more, and is not called silent', async () => {
  const phone = await setUpPhone();
  await send(phone, 'daily-busy');
  assert.equal((await server.call('POST', '/stopped', { key: phone.key })).status, 204);
  assert.equal((await server.rows('phones'))[0].ended_on, '2027-01-10');
  assert.equal((await server.rows('reports')).length, 1);
  assert.equal(await send(phone, 'daily-busy'), 401);
  server.clock.now += 8 * DAY;
  await server.hourly();
  assert.equal(server.mailbox.sent.length, 0);
  assert.equal((await server.call('DELETE', '/phone', { key: phone.key })).status, 204);
  assert.deepEqual(await server.rows('reports'), []);
});

test('without working email, alerts are given up after three days and still deleted after 90', async () => {
  const phone = await setUpPhone();
  server.mailbox.isBroken = true;
  await send(phone, 'problem-crash');
  for (let day = 0; day < 4; day++) {
    server.clock.now += DAY;
    await server.hourly();
  }
  server.mailbox.isBroken = false;
  await server.hourly();
  assert.equal(server.mailbox.sent.length, 0);
  server.clock.now += 87 * DAY;
  await server.hourly();
  assert.deepEqual((await server.rows('alerts')).filter((alert) => alert.code === 'crash'), []);
});

test('an update that brings a new kind of failure is noticed, old ones are not', async () => {
  const phone = await setUpPhone();
  await send(phone, 'daily-busy');
  assert.equal(server.mailbox.sent.length, 0, 'there is nothing to compare the first version with');
  server.clock.now += DAY;
  const tasks = { load_inbox: { incomplete: { google: 1 } }, open_document: { failed: { storage: 1, offline: 4 } } };
  await send(phone, 'daily-busy', { day: dayAt(), app: '0.2.0', tasks });
  const alerts = await server.rows('alerts');
  assert.deepEqual(alerts.map((alert) => [alert.code, alert.detail]), [['new_failure', 'open_document failed storage']]);
});

test('a silent week sends one email, until the phone is heard from again', async () => {
  const phone = await setUpPhone();
  await send(phone, 'daily-quiet');
  server.clock.now += 6 * DAY;
  await server.hourly();
  assert.equal(server.mailbox.sent.length, 0);
  server.clock.now += DAY;
  await server.hourly();
  server.clock.now += DAY;
  await server.hourly();
  assert.equal(server.mailbox.sent.length, 1);
  assert.match(server.mailbox.sent[0].subject, /^No data for a week\. The phone may be unused/);
  await send(phone, 'daily-quiet', { day: dayAt() });
  server.clock.now += 7 * DAY;
  await server.hourly();
  assert.equal(server.mailbox.sent.length, 2);
});

test('nobody is told about silence after sharing stopped', async () => {
  const phone = await setUpPhone();
  await server.call('DELETE', '/phone', { key: phone.key });
  server.clock.now += 30 * DAY;
  await server.hourly();
  assert.equal(server.mailbox.sent.length, 0);
});

test('reports go after 90 days, the consent record a year after sharing ended', async () => {
  const phone = await setUpPhone();
  await send(phone, 'daily-busy');
  await send(phone, 'problem-crash');
  server.clock.now += 90 * DAY;
  await server.hourly();
  assert.equal((await server.rows('reports')).length, 2);
  server.clock.now += DAY;
  await server.hourly();
  assert.deepEqual(await server.rows('reports'), []);
  assert.deepEqual(await server.rows('failures'), []);
  await server.call('DELETE', '/phone', { key: phone.key });
  server.clock.now += 365 * DAY;
  await server.hourly();
  assert.equal((await server.rows('phones')).length, 1);
  server.clock.now += DAY;
  await server.hourly();
  assert.equal((await server.rows('phones')).length, 0);
});
