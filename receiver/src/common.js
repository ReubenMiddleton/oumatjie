export const DAY_MILLIS = 86_400_000;

export const dayOf = (now) => new Date(now).toISOString().slice(0, 10);
export const daysBefore = (now, days) => dayOf(now - days * DAY_MILLIS);

export async function sha256(text) {
  const digest = await crypto.subtle.digest('SHA-256', new TextEncoder().encode(text));
  return [...new Uint8Array(digest)].map((byte) => byte.toString(16).padStart(2, '0')).join('');
}

export function randomHex(bytes) {
  return [...crypto.getRandomValues(new Uint8Array(bytes))].map((byte) => byte.toString(16).padStart(2, '0')).join('');
}

/** 256 random bits as 43 URL-safe characters. */
export function randomKey() {
  const bytes = crypto.getRandomValues(new Uint8Array(32));
  return btoa(String.fromCharCode(...bytes)).replaceAll('+', '-').replaceAll('/', '_').replaceAll('=', '');
}

/**
 * Ends a statement that stores something from a phone, whose id is its last value. A deletion can
 * arrive while a report is being handled, and nothing may be stored after it.
 */
export const IS_SHARING = 'EXISTS (SELECT 1 FROM phones WHERE id = ? AND ended_on IS NULL)';

export const endSharing = (db, phone, today) =>
  db.prepare('UPDATE phones SET ended_on = COALESCE(ended_on, ?) WHERE id = ?').bind(today, phone).run();

/** Removes everything a phone sent. Its row keeps only the key's hash and the consent record. */
export async function deletePhone(db, phone, today) {
  await db.batch([
    db.prepare('DELETE FROM reports WHERE phone = ?').bind(phone),
    db.prepare('DELETE FROM alerts WHERE phone = ?').bind(phone),
    db.prepare('DELETE FROM failures WHERE phone = ?').bind(phone),
    db.prepare(
      `UPDATE phones SET install = NULL, last_report_on = NULL, silence_emailed_on = NULL,
       ended_on = COALESCE(ended_on, ?) WHERE id = ?`,
    ).bind(today, phone),
  ]);
}
