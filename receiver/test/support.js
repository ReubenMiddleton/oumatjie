import { readFileSync, readdirSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { getPlatformProxy } from 'wrangler';
import ingest from '../src/ingest.js';

export const NOON = Date.parse('2027-01-10T12:00:00Z');
export const DAY = 86_400_000;

const read = (path) => readFileSync(new URL(path, import.meta.url), 'utf8');

export function fixtures(kind) {
  return readdirSync(new URL(`fixtures/${kind}/`, import.meta.url))
    .map((file) => ({ name: file.replace('.json', ''), report: JSON.parse(read(`fixtures/${kind}/${file}`)) }));
}

export const fixture = (name) => JSON.parse(read(`fixtures/allowed/${name}.json`));

/** The real database engine, in memory. */
export async function emptyDatabase() {
  const configPath = fileURLToPath(new URL('../wrangler.ingest.jsonc', import.meta.url));
  const { env: { DB }, dispose } = await getPlatformProxy({ configPath, persist: false });
  const sql = read('../migrations/0001_init.sql').replace(/^--.*$/gm, '');
  await DB.batch(sql.split(';').map((it) => it.trim()).filter(Boolean).map((statement) => DB.prepare(statement)));
  return { DB, close: dispose };
}

/** The receiver on an empty database, with a clock that tests can move, and a mailbox that only remembers. */
export async function receiver() {
  const { DB, close } = await emptyDatabase();
  const clock = { now: NOON };
  const mailbox = { sent: [], isBroken: false };
  const env = {
    DB,
    now: () => clock.now,
    EMAIL: {
      async send(message) {
        if (mailbox.isBroken) throw new Error('mail is down');
        mailbox.sent.push(message);
      },
    },
    ALERT_TO: 'developer@example.com',
    ALERT_FROM: 'alerts@example.com',
    DASHBOARD_URL: 'https://problems.example.com',
  };
  const call = (method, path, { key, body } = {}) => ingest.fetch(new Request(`https://reports.example.com${path}`, {
    method,
    headers: key ? { Authorization: `Bearer ${key}` } : {},
    body: body === undefined ? undefined : typeof body === 'string' ? body : JSON.stringify(body),
  }), env);
  return {
    env,
    clock,
    mailbox,
    call,
    hourly: () => ingest.scheduled({}, env),
    rows: async (table) => (await DB.prepare(`SELECT * FROM ${table}`).all()).results,
    close,
  };
}
