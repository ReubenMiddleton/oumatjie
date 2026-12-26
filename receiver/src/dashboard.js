// The private side: a plain list of problems, for the one person who receives the reports.
// The full dashboard is a later milestone (O3).
import { isAllowedVisitor } from './access.js';
import { TITLES } from './alerts.js';
import { dayOf, deletePhone, endSharing } from './common.js';
import { createSetupCode } from './setup-codes.js';

const HEADERS = {
  'Content-Type': 'text/html; charset=utf-8',
  'Cache-Control': 'no-store',
  'Content-Security-Policy': "default-src 'none'; style-src 'unsafe-inline'; form-action 'self'; frame-ancestors 'none'; base-uri 'none'",
  'Referrer-Policy': 'same-origin',
  'X-Content-Type-Options': 'nosniff',
};

export default {
  async fetch(request, env) {
    if (!await isAllowedVisitor(request, env, Date.now())) return new Response('Not allowed', { status: 403 });
    return handle(request, env, Date.now());
  },
};

/** Everything behind the door. Only call this for a visitor who was let in. */
export async function handle(request, env, now) {
  const url = new URL(request.url);
  if (request.method === 'GET' && url.pathname === '/') return html(await home(env, now));
  if (request.method !== 'POST') return new Response('Not found', { status: 404 });
  // Another website could otherwise press these buttons through the visitor's own browser.
  if (request.headers.get('Origin') !== url.origin) return new Response('Not allowed', { status: 403 });

  if (url.pathname === '/setup-code') return html(await home(env, now, await createSetupCode(env.DB, now)));
  const phone = Number((await request.formData()).get('phone'));
  if (url.pathname === '/stopped') {
    await endSharing(env.DB, phone, dayOf(now));
  } else if (url.pathname === '/delete') {
    await deletePhone(env.DB, phone, dayOf(now));
  } else {
    return new Response('Not found', { status: 404 });
  }
  return new Response(null, { status: 303, headers: { Location: '/' } });
}

const html = (body) => new Response(body, { headers: HEADERS });
const escape = (value) => String(value).replace(/[&<>"']/g, (letter) => `&#${letter.charCodeAt(0)};`);

async function home(env, now, setupCode) {
  const { results: phones } = await env.DB.prepare('SELECT * FROM phones ORDER BY ended_on IS NOT NULL, id DESC').all();
  const sections = await Promise.all(phones.map((phone) => phoneSection(env, phone)));
  return `<!doctype html><html lang="en"><meta charset="utf-8"><meta name="viewport" content="width=device-width">
<title>Oumatjie problems</title>
<style>
body{font:16px/1.5 system-ui,sans-serif;max-width:50rem;margin:2rem auto;padding:0 1rem;color:#1b1b1b;background:#fff}
section{border-top:1px solid #ccc;margin-top:2rem}code,pre{font-size:.85rem;overflow-x:auto}
td,th{text-align:left;padding:.3rem 1rem .3rem 0;vertical-align:top}button{font:inherit;padding:.4rem .8rem;margin:.25rem 0}
.code{font-size:2rem;font-weight:bold;letter-spacing:.1em}
</style>
<h1>Oumatjie problems</h1>
<p>This is not a welfare check. No reports can mean a flat battery, a holiday, or that sharing was stopped.</p>
${setupCode ? `<p>Setup code, valid once for 10 minutes:</p><p class="code">${escape(setupCode)}</p>` : ''}
<form method="post" action="/setup-code"><button>New setup code</button></form>
${sections.join('') || '<p>No phone has been set up yet.</p>'}</html>`;
}

async function phoneSection(env, phone) {
  const consent = `Agreed on ${escape(phone.agreed_on)} to wording ${escape(phone.wording)}.`
    + (phone.ended_on ? ` Ended on ${escape(phone.ended_on)}.` : '');
  if (!phone.install) return `<section><h2>Deleted phone</h2><p>${consent}</p></section>`;

  const { results: alerts } = await env.DB.prepare('SELECT * FROM alerts WHERE phone = ? ORDER BY day DESC LIMIT 100')
    .bind(phone.id).all();
  const { results: reports } = await env.DB.prepare('SELECT day, identity, body FROM reports WHERE phone = ? ORDER BY day DESC, identity')
    .bind(phone.id).all();
  const latest = reports.find((report) => report.identity === 'daily');
  return `<section><h2>Phone ${escape(phone.id)}</h2>
<p>${consent} Last report: ${escape(phone.last_report_on ?? 'none yet')}.</p>
${latest ? notes(JSON.parse(latest.body), env.LATEST_APP) : ''}
<table><tr><th>Day</th><th>Problem</th><th>Email</th></tr>
${alerts.map((alert) => `<tr><td>${escape(alert.day)}</td><td>${escape(TITLES[alert.code] ?? alert.code)}
${alert.detail ? `<br><code>${escape(alert.detail)}</code>` : ''}</td><td>${escape(alert.email)}</td></tr>`).join('')}</table>
${alerts.length === 0 ? '<p>No problems.</p>' : ''}
<details><summary>Every report from the last 90 days (${reports.length})</summary>
${reports.map((report) => `<pre>${escape(JSON.stringify(JSON.parse(report.body), null, 2))}</pre>`).join('')}</details>
${phone.ended_on ? '' : button('/stopped', phone.id, 'Sharing was stopped today: accept no more reports')}
${button('/delete', phone.id, 'Delete everything from this phone, for good')}</section>`;
}

function notes(report, latestApp) {
  const found = [];
  if (report.low_storage) found.push('The phone is almost full.');
  if (latestApp && report.app !== latestApp) found.push(`It runs version ${report.app}, not ${latestApp}.`);
  return found.map((note) => `<p><strong>${escape(note)}</strong></p>`).join('');
}

const button = (action, phone, label) =>
  `<form method="post" action="${action}"><input type="hidden" name="phone" value="${escape(phone)}"><button>${label}</button></form>`;
