import { sha256 } from './common.js';

// No 0/O, 1/I/L or U, which are easily mixed up when read aloud.
const LETTERS = '23456789ABCDEFGHJKMNPQRSTVWXYZ';
const LENGTH = 10;
const VALID_MILLIS = 10 * 60_000;
const MAX_WRONG_ATTEMPTS = 5;

/** Makes the only valid setup code. It works once, for ten minutes. */
export async function createSetupCode(db, now) {
  let code = '';
  while (code.length < LENGTH) {
    const [byte] = crypto.getRandomValues(new Uint8Array(1));
    // Skips the few values that would make some letters likelier than others.
    if (byte < 256 - (256 % LETTERS.length)) code += LETTERS[byte % LETTERS.length];
  }
  await db.batch([
    db.prepare('DELETE FROM setup_codes'),
    db.prepare('INSERT INTO setup_codes (code_hash, expires_at) VALUES (?, ?)').bind(await sha256(code), now + VALID_MILLIS),
  ]);
  return `${code.slice(0, 5)}-${code.slice(5)}`;
}

/** True once for the right code. A wrong one brings the current code closer to being locked. */
export async function useSetupCode(db, typed, now) {
  const code = typed.toUpperCase().replace(/[^0-9A-Z]/g, '');
  const used = await db.prepare(
    'DELETE FROM setup_codes WHERE code_hash = ? AND expires_at > ? AND wrong_attempts < ?',
  ).bind(await sha256(code), now, MAX_WRONG_ATTEMPTS).run();
  if (used.meta.changes === 1) return true;
  await db.prepare('UPDATE setup_codes SET wrong_attempts = wrong_attempts + 1').run();
  return false;
}
