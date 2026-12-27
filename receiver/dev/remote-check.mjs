// Checks the test copy of the receiver on Cloudflare, with made-up reports. See README.md, "Test copy".
// It always uses the `test` environment, so it cannot touch the live database.
//
//   node dev/remote-check.mjs <address of oumatjie-reports-test> <step> [--local]
//
// Steps: basics, alerts, before-hourly, after-hourly, clear. `--local` is for trying this script itself.
import assert from 'node:assert/strict';
import { execFileSync } from 'node:child_process';
import { fileURLToPath } from 'node:url';
import { dayOf, daysBefore, randomHex, sha256 } from '../src/common.js';
import { fixture, fixtures } from '../test/support.js';

const [address, step, place] = process.argv.slice(2);
const isLocal = place === '--local';
const { hostname } = new URL(address);
assert.ok(isLocal ? hostname === '127.0.0.1' : hostname.startsWith('oumatjie-reports-test.'), 'Not the test copy');

const now = Date.now();
const today = dayOf(now);
const TABLES = ['reports', 'alerts', 'failures', 'setup_codes', 'phones'];

const root = fileURLToPath(new URL('..', import.meta.url));
const wrangler = fileURLToPath(new URL('../node_modules/wrangler/bin/wrangler.js', import.meta.url));

/** Values written into [sql] come only from this file. */
function query(sql) {
  const output = execFileSync(process.execPath, [
    wrangler, 'd1', 'execute', 'oumatjie-reports-test', '-c', 'wrangler.ingest.jsonc', '-e', 'test',
    isLocal ? '--local' : '--remote', '--json', '--yes', '--command', sql,
  ], { cwd: root, encoding: 'utf8', stdio: ['ignore', 'pipe', 'inherit'] });
  return JSON.parse(output.slice(output.indexOf('['))).at(-1).results;
}

async function call(method, path, { key, body } = {}) {
  const response = await fetch(new URL(path, address), {
    method,
    headers: key ? { Authorization: `Bearer ${key}` } : {},
    body: body === undefined || typeof body === 'string' ? body : JSON.stringify(body),
  });
  return { status: response.status, text: await response.text() };
}

async function expect(what, status, request) {
  const answer = await request;
  assert.equal(answer.status, status, what);
  console.log(`ok  ${what}`);
  return answer;
}

/** The same row that the "New setup code" button makes. */
async function setupCode(code, { expiresAt = now + 600_000, wrongAttempts = 0 } = {}) {
  query(`DELETE FROM setup_codes; INSERT INTO setup_codes VALUES ('${await sha256(code)}', ${expiresAt}, ${wrongAttempts})`);
  return code;
}

const pair = (code) => call('POST', '/pair', { body: { code, wording: 1, agreed: today } });
const newCode = () => randomHex(5).toUpperCase();

async function newPhone() {
  const phone = JSON.parse((await expect('a phone is set up', 200, pair(await setupCode(newCode())))).text);
  return { ...phone, id: query(`SELECT id FROM phones WHERE install = '${phone.install}'`)[0].id };
}

const send = (phone, report, changes = {}) =>
  call('PUT', '/reports', { key: phone.key, body: { ...report, install: phone.install, day: today, ...changes } });

const rowsOf = (phone) => query(
  `SELECT (SELECT COUNT(*) FROM reports WHERE phone = ${phone.id}) AS reports,
   (SELECT COUNT(*) FROM alerts WHERE phone = ${phone.id}) AS alerts,
   (SELECT COUNT(*) FROM failures WHERE phone = ${phone.id}) AS failures`,
)[0];

const steps = {
  async basics() {
    await expect('a wrong setup code is refused', 403, pair(newCode()));
    await expect('an expired setup code is refused', 403, pair(await setupCode(newCode(), { expiresAt: now - 1 })));
    const guessed = await setupCode(newCode());
    for (let guess = 1; guess <= 5; guess++) await expect(`wrong guess ${guess} is refused`, 403, pair(newCode()));
    await expect('after five wrong guesses even the right code is refused', 403, pair(guessed));
    const used = await setupCode(newCode());
    await expect('a right code works', 200, pair(used));
    await expect('but only once', 403, pair(used));

    const phone = await newPhone();
    const other = await newPhone();
    for (const { name, report } of fixtures('refused')) {
      // A fixture that is about a wrong day or a wrong shape has to keep it.
      const body = report?.day === fixture('daily-quiet').day ? { ...report, install: phone.install, day: today } : report;
      await expect(`refused: ${name}`, 400, call('PUT', '/reports', { key: phone.key, body: JSON.stringify(body) }));
    }
    await expect('refused: too large', 413, call('PUT', '/reports', { key: phone.key, body: 'x'.repeat(8193) }));
    await expect('refused: no key', 401, call('PUT', '/reports', { body: fixture('daily-quiet') }));
    await expect('refused: an unknown key', 401, send({ ...phone, key: 'A'.repeat(43) }, fixture('daily-quiet')));
    await expect('refused: a report for another phone', 400, send(phone, fixture('daily-quiet'), { install: other.install }));
    assert.deepEqual(rowsOf(phone), { reports: 0, alerts: 0, failures: 0 });
    console.log('ok  nothing refused was stored');

    await expect('a daily report is accepted', 204, send(phone, fixture('daily-busy')));
    await expect('and one from the other phone', 204, send(other, fixture('daily-quiet')));
    for (const path of ['/', '/reports', '/phone', '/setup-code']) {
      const { text } = await expect(`a key cannot read ${path}`, 404, call('GET', path, { key: phone.key }));
      assert.equal(text, '');
    }

    await expect('a phone deletes its reports', 204, call('DELETE', '/phone', { key: phone.key }));
    assert.deepEqual(rowsOf(phone), { reports: 0, alerts: 0, failures: 0 });
    assert.equal(rowsOf(other).reports, 1);
    const [left] = query(`SELECT * FROM phones WHERE id = ${phone.id}`);
    assert.deepEqual(left, {
      id: phone.id, install: null, key_hash: await sha256(phone.key), wording: 1, agreed_on: today, ended_on: today,
      last_report_on: null, silence_emailed_on: null,
    });
    console.log('ok  only the key\'s hash and the consent record are left, and the other phone kept its report');
    await expect('a late report is refused', 401, send(phone, fixture('daily-quiet')));
    await expect('deleting again still succeeds', 204, call('DELETE', '/phone', { key: phone.key }));
    await expect('sharing is stopped', 204, call('POST', '/stopped', { key: other.key }));
    await expect('then reports are refused', 401, send(other, fixture('daily-quiet')));
  },

  /** Expect six emails: a crash, four others, and the urgent one. Run `clear` first: the limit is for each day. */
  async alerts() {
    const phone = await newPhone();
    const plain = fixture('problem-inbox-failing');
    await expect('a crash is accepted', 204, send(phone, fixture('problem-crash')));
    await expect('the same crash again is accepted', 204, send(phone, fixture('problem-crash'), { repeats: 3 }));
    for (const problem of ['freeze', 'signed_out', 'sign_in_failing', 'inbox_failing', 'message_failing']) {
      await expect(`${problem} is accepted`, 204, send(phone, plain, { problem }));
    }
    await expect('start_failed is accepted', 204, send(phone, fixture('problem-crash'), { problem: 'start_failed' }));
    const alerts = query(`SELECT code, email FROM alerts WHERE phone = ${phone.id} ORDER BY rowid`);
    console.table(alerts);
    assert.deepEqual(alerts.map(({ email }) => email), ['sent', 'sent', 'sent', 'sent', 'sent', 'held', 'sent']);
    console.log('ok  now check the inbox: six emails, one of them urgent, none with any detail');
  },

  /** Makes old, silent and unsent rows for the hourly job to find. Expect two emails after it has run. */
  async 'before-hourly'() {
    const body = JSON.stringify(fixture('daily-quiet'));
    const phone = (name, agreedOn, endedOn, lastReportOn) =>
      `INSERT INTO phones (install, key_hash, wording, agreed_on, ended_on, last_report_on)
       VALUES ('${name}', '${name}', 1, '${agreedOn}', ${endedOn}, '${lastReportOn}')`;
    const idOf = (name) => `(SELECT id FROM phones WHERE key_hash = '${name}')`;
    const report = (day) => `INSERT INTO reports VALUES (${idOf('hourly-active')}, '${day}', 'daily', '0.1.0', '${body}', '${day}')`;
    query([
      ...TABLES.map((table) => `DELETE FROM ${table}`),
      phone('hourly-active', daysBefore(now, 100), 'NULL', today),
      phone('hourly-silent', daysBefore(now, 30), 'NULL', daysBefore(now, 8)),
      phone('hourly-long-gone', daysBefore(now, 500), `'${daysBefore(now, 366)}'`, daysBefore(now, 400)),
      report(daysBefore(now, 91)),
      report(daysBefore(now, 89)),
      `INSERT INTO alerts VALUES (${idOf('hourly-active')}, '${today}', 'crash', '', '${today}', 'failed', '${today}')`,
      `INSERT INTO setup_codes VALUES ('expired', ${now - 1}, 0)`,
    ].join(';\n'));
    console.log('ok  ready. The hourly job runs at 17 minutes past the hour. Then run after-hourly');
  },

  async 'after-hourly'() {
    assert.deepEqual(query('SELECT day FROM reports'), [{ day: daysBefore(now, 89) }]);
    console.log('ok  the 91-day-old report is gone, the 89-day-old one is kept');
    assert.deepEqual(query('SELECT key_hash FROM phones ORDER BY key_hash').map((it) => it.key_hash), ['hourly-active', 'hourly-silent']);
    console.log('ok  a consent record more than a year after stopping is gone');
    assert.deepEqual(query('SELECT * FROM setup_codes'), []);
    console.log('ok  the expired setup code is gone');
    assert.deepEqual(query('SELECT code, email FROM alerts ORDER BY code'), [{ code: 'crash', email: 'sent' }, { code: 'silent', email: 'sent' }]);
    console.log('ok  the unsent email was sent, and one about the silent phone. Check that both arrived');
  },

  async clear() {
    query(TABLES.map((table) => `DELETE FROM ${table}`).join(';'));
    console.log('ok  the test database is empty');
  },
};

assert.ok(Object.hasOwn(steps, step), `Unknown step. Use one of: ${Object.keys(steps).join(', ')}`);
await steps[step]();
