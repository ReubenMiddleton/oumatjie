// The public side: phones set themselves up, add reports and delete their own. It can never show one.
import { housekeeping, raise } from './alerts.js';
import { dayOf, daysBefore, deletePhone, endSharing, IS_SHARING, randomHex, randomKey, sha256 } from './common.js';
import { failuresIn, isAllowedReport, isDay, MAX_REPORT_BYTES } from './schema.js';
import { useSetupCode } from './setup-codes.js';

const MAX_REPORTS_A_DAY = 40;
const OLDEST_REPORT_DAYS = 15;

const answer = (status) => new Response(null, { status });

export default {
  async fetch(request, env) {
    const { pathname } = new URL(request.url);
    const now = env.now?.() ?? Date.now();
    switch (`${request.method} ${pathname}`) {
      case 'POST /pair': return pair(request, env, now);
      case 'PUT /reports': return addReport(request, env, now);
      case 'POST /stopped': return stop(request, env, now);
      case 'DELETE /phone': return deleteReports(request, env, now);
      default: return answer(404);
    }
  },
  async scheduled(_event, env) {
    await housekeeping(env, env.now?.() ?? Date.now());
  },
};

async function pair(request, env, now) {
  const body = await readJson(request, 500);
  const isValid = typeof body?.code === 'string' && Number.isInteger(body.wording) && isDay(body.agreed);
  if (!isValid) return answer(400);
  if (!await useSetupCode(env.DB, body.code, now)) return answer(403);
  const install = randomHex(16);
  const key = randomKey();
  await env.DB.prepare('INSERT INTO phones (install, key_hash, wording, agreed_on) VALUES (?, ?, ?, ?)')
    .bind(install, await sha256(key), body.wording, body.agreed).run();
  return Response.json({ install, key }, { headers: { 'Cache-Control': 'no-store' } });
}

async function addReport(request, env, now) {
  const phone = await phoneFor(request, env.DB);
  if (!phone || phone.ended_on) return answer(401);
  const report = await readJson(request, MAX_REPORT_BYTES);
  if (report === TOO_LARGE) return answer(413);
  const today = dayOf(now);
  const isAllowed = isAllowedReport(report)
    && report.install === phone.install
    && report.day >= daysBefore(now, OLDEST_REPORT_DAYS)
    && report.day <= daysBefore(now, -1);
  if (!isAllowed) return answer(400);

  // A stolen key could otherwise fill the database.
  const { count } = await env.DB.prepare('SELECT COUNT(*) AS count FROM reports WHERE phone = ? AND received_on = ?')
    .bind(phone.id, today).first();
  if (count >= MAX_REPORTS_A_DAY) return answer(429);

  // The same problem on the same day, sent again with a higher count, replaces the earlier one.
  const identity = report.kind === 'daily' ? 'daily' : [report.problem, report.type, report.at?.[0]].join('|');
  const [stored] = await env.DB.batch([
    env.DB.prepare(
      `INSERT OR REPLACE INTO reports (phone, day, identity, app, body, received_on)
       SELECT ?, ?, ?, ?, ?, ? WHERE ${IS_SHARING}`,
    ).bind(phone.id, report.day, identity, report.app, JSON.stringify(report), today, phone.id),
    env.DB.prepare('UPDATE phones SET last_report_on = ?, silence_emailed_on = NULL WHERE id = ? AND ended_on IS NULL')
      .bind(today, phone.id),
  ]);
  if (stored.meta.changes === 0) return answer(401);
  if (report.kind === 'problem') {
    await raise(env, phone.id, report.day, report.problem, '', now);
  } else {
    await noticeNewFailures(env, phone.id, report, now);
  }
  return answer(204);
}

/** A failure that no earlier version showed is the best sign that an update broke something. */
async function noticeNewFailures(env, phone, report, now) {
  const failures = failuresIn(report);
  if (failures.length === 0) return;
  const earlier = await env.DB.prepare("SELECT 1 FROM reports WHERE phone = ? AND identity = 'daily' AND app <> ? LIMIT 1")
    .bind(phone, report.app).first();
  for (const failure of failures) {
    const known = await env.DB.prepare('SELECT 1 FROM failures WHERE phone = ? AND failure = ? LIMIT 1')
      .bind(phone, failure).first();
    await env.DB.prepare(`INSERT OR REPLACE INTO failures (phone, app, failure, last_day) SELECT ?, ?, ?, ? WHERE ${IS_SHARING}`)
      .bind(phone, report.app, failure, report.day, phone).run();
    if (earlier && !known) await raise(env, phone, report.day, 'new_failure', failure, now);
  }
}

/** Sharing was stopped on the phone. What it sent stays until it is 90 days old, or deleted. */
async function stop(request, env, now) {
  const phone = await phoneFor(request, env.DB);
  if (!phone) return answer(401);
  await endSharing(env.DB, phone.id, dayOf(now));
  return answer(204);
}

/** Also works for a cancelled key, and for one that is unknown: then there is nothing left to delete. */
async function deleteReports(request, env, now) {
  if (!keyIn(request)) return answer(401);
  const phone = await phoneFor(request, env.DB);
  if (phone) await deletePhone(env.DB, phone.id, dayOf(now));
  return answer(204);
}

const keyIn = (request) => request.headers.get('Authorization')?.match(/^Bearer ([\w-]{43})$/)?.[1];

async function phoneFor(request, db) {
  const key = keyIn(request);
  return key ? db.prepare('SELECT id, install, ended_on FROM phones WHERE key_hash = ?').bind(await sha256(key)).first() : null;
}

const TOO_LARGE = Symbol('too large');

/** Null for anything that is not JSON. Stops reading once there is more than [limit] bytes. */
async function readJson(request, limit) {
  const chunks = [];
  let size = 0;
  for await (const chunk of request.body ?? []) {
    size += chunk.byteLength;
    if (size > limit) return TOO_LARGE;
    chunks.push(chunk);
  }
  try {
    return JSON.parse(await new Blob(chunks).text());
  } catch {
    return null;
  }
}
