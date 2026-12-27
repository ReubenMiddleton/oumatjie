import { dayOf, daysBefore, IS_SHARING } from './common.js';

const EMAILS_A_DAY = 5;
const SILENT_DAYS = 7;
const KEEP_DAYS = 90;
const KEEP_CONSENT_DAYS = 365;
const RETRY_DAYS = 3;

export const TITLES = {
  crash: 'Oumatjie crashed',
  freeze: 'Oumatjie froze',
  start_failed: 'URGENT: Oumatjie cannot start',
  signed_out: 'Google wants a new sign-in',
  sign_in_failing: 'Signing in keeps failing',
  inbox_failing: 'The inbox keeps failing to load',
  message_failing: 'Messages will not open',
  document_failing: 'Documents will not open',
  recorder_off: 'Problem reports have switched themselves off',
  new_failure: 'A new kind of failure since the update',
  silent: 'No data for a week. The phone may be unused or offline, or sharing was stopped',
};

/** Notes something worth knowing, and emails about it at most once for each problem and day. */
export async function raise(env, phone, day, code, detail, now) {
  const today = dayOf(now);
  const added = await env.DB.prepare(
    `INSERT OR IGNORE INTO alerts (phone, day, code, detail, raised_on, email, email_on)
     SELECT ?, ?, ?, ?, ?, 'failed', ? WHERE ${IS_SHARING}`,
  ).bind(phone, day, code, detail, today, today, phone).run();
  if (added.meta.changes === 1) await email(env, { phone, day, code, detail }, now);
}

async function email(env, alert, now) {
  const today = dayOf(now);
  const { sent } = await env.DB.prepare("SELECT COUNT(*) AS sent FROM alerts WHERE email = 'sent' AND email_on = ?")
    .bind(today).first();
  // Not being able to start always gets through.
  let result = sent >= EMAILS_A_DAY && alert.code !== 'start_failed' ? 'held' : 'sent';
  if (result === 'sent') {
    try {
      await env.EMAIL.send({
        to: env.ALERT_TO,
        from: env.ALERT_FROM,
        subject: TITLES[alert.code],
        // No detail: an email outlives the reports and is outside anyone's deletion button.
        text: `${TITLES[alert.code]}.\n\nThe problem list on your computer has the details.\n`,
      });
    } catch {
      result = 'failed';
    }
  }
  await env.DB.prepare('UPDATE alerts SET email = ?, email_on = ? WHERE phone = ? AND day = ? AND code = ? AND detail = ?')
    .bind(result, today, alert.phone, alert.day, alert.code, alert.detail).run();
}

/** Runs every hour: tries failed emails again, notices silence, and deletes what is too old. */
export async function housekeeping(env, now) {
  const today = dayOf(now);
  await deleteOld(env.DB, now);

  const failed = await env.DB.prepare("SELECT phone, day, code, detail FROM alerts WHERE email = 'failed' AND raised_on >= ?")
    .bind(daysBefore(now, RETRY_DAYS)).all();
  for (const alert of failed.results) await email(env, alert, now);

  const silent = await env.DB.prepare(
    `SELECT id FROM phones WHERE ended_on IS NULL AND silence_emailed_on IS NULL
     AND COALESCE(last_report_on, agreed_on) <= ?`,
  ).bind(daysBefore(now, SILENT_DAYS)).all();
  for (const { id } of silent.results) {
    await env.DB.prepare('UPDATE phones SET silence_emailed_on = ? WHERE id = ?').bind(today, id).run();
    await raise(env, id, today, 'silent', '', now);
  }
}

function deleteOld(db, now) {
  const oldest = daysBefore(now, KEEP_DAYS);
  return db.batch([
    db.prepare('DELETE FROM reports WHERE received_on < ?').bind(oldest),
    db.prepare('DELETE FROM alerts WHERE raised_on < ?').bind(oldest),
    db.prepare('DELETE FROM failures WHERE last_day < ?').bind(oldest),
    db.prepare('DELETE FROM setup_codes WHERE expires_at < ?').bind(now),
    db.prepare('DELETE FROM phones WHERE ended_on < ?').bind(daysBefore(now, KEEP_CONSENT_DAYS)),
  ]);
}
