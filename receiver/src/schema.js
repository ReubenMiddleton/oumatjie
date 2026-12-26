// Everything a report may hold. The app builds reports from the same list
// (app/src/main/java/com/granify/app/sharing), and test/fixtures is shared by both test suites.
// Anything not listed here is refused, so nothing unexpected is ever stored.

export const MAX_REPORT_BYTES = 8192;

const TASKS = ['sign_in', 'restore', 'reconnect', 'load_inbox', 'open_message', 'open_document'];
const PLAIN_OUTCOMES = ['ok', 'cancelled', 'needs_google', 'abandoned'];
const OUTCOMES_WITH_REASON = ['failed', 'incomplete'];
const REASONS = ['offline', 'timeout', 'google', 'play_services', 'storage', 'unknown'];
const HEALTH = ['starts', 'crashes', 'freezes', 'frozen_frames', 'system_kills', 'dropped'];
const SCREENS = ['sign_in', 'checking', 'unavailable', 'inbox', 'settings'];
export const PROBLEMS = [
  'crash', 'freeze', 'start_failed', 'signed_out', 'sign_in_failing',
  'inbox_failing', 'message_failing', 'document_failing', 'recorder_off',
];
const PROBLEMS_WITH_LOCATION = ['crash', 'start_failed'];

const PACKAGES = [
  'com.granify.app.', 'android.', 'androidx.', 'java.', 'javax.', 'kotlin.', 'kotlinx.', 'okhttp3.', 'retrofit2.',
  'com.google.android.gms.',
];
// The app applies the same two patterns (sharing/CrashNote.kt).
const TYPE = /^[A-Za-z][\w$]*(\.[A-Za-z][\w$]*){1,12}$/;
const LOCATION = /^[A-Za-z][\w$]*(\.[A-Za-z][\w$-]*){1,12}\.[\w$<>-]{1,100}:\d{1,6}$/;

const oneOf = (allowed) => (value) => allowed.includes(value);
const count = (value) => Number.isInteger(value) && value >= 0 && value <= 1_000_000;
const status = (value) => Number.isInteger(value) && ((value >= 1 && value <= 99) || (value >= 400 && value <= 599));
const isObject = (value) => typeof value === 'object' && value !== null && !Array.isArray(value);
const fromKnownCode = (pattern) => (value) =>
  typeof value === 'string' && value.length <= 300 && pattern.test(value) && PACKAGES.some((it) => value.startsWith(it));

/** Every key must be known and pass its check. Keys without `?` must be there. */
function object(fields) {
  const checks = new Map();
  const required = [];
  for (const [name, check] of Object.entries(fields)) {
    const key = name.replace(/\?$/, '');
    checks.set(key, check);
    if (key === name) required.push(key);
  }
  return (value) => isObject(value)
    && required.every((key) => Object.hasOwn(value, key))
    && Object.entries(value).every(([key, item]) => checks.has(key) && checks.get(key)(item));
}

const each = (names, check) => Object.fromEntries(names.map((name) => [name, check]));
const optional = (names, check) => each(names.map((name) => `${name}?`), check);

const common = {
  schema: (value) => value === 1,
  install: (value) => typeof value === 'string' && /^[0-9a-f]{32}$/.test(value),
  day: isDay,
  platform: (value) => value === 'android',
  app: (value) => typeof value === 'string' && /^\d{1,4}(\.\d{1,4}){1,3}$/.test(value),
  os: (value) => Number.isInteger(value) && value >= 28 && value <= 99,
};

const daily = object({
  ...common,
  kind: (value) => value === 'daily',
  low_storage: (value) => typeof value === 'boolean',
  health: object(each(HEALTH, count)),
  'tasks?': object(optional(TASKS, object({
    ...optional(PLAIN_OUTCOMES, count),
    ...optional(OUTCOMES_WITH_REASON, object(optional(REASONS, count))),
  }))),
  'google_status?': (value) => isObject(value)
    && Object.entries(value).every(([code, times]) => /^\d{1,3}$/.test(code) && status(Number(code)) && count(times)),
});

const problem = object({
  ...common,
  kind: (value) => value === 'problem',
  problem: oneOf(PROBLEMS),
  repeats: count,
  'status?': status,
  'type?': fromKnownCode(TYPE),
  'at?': (value) => Array.isArray(value) && value.length >= 1 && value.length <= 8 && value.every(fromKnownCode(LOCATION)),
  'screen?': oneOf(SCREENS),
  'last_task?': oneOf(TASKS),
});

const LOCATION_FIELDS = ['type', 'at', 'screen', 'last_task'];

export function isAllowedReport(report) {
  if (daily(report)) return true;
  return problem(report)
    && (PROBLEMS_WITH_LOCATION.includes(report.problem) || LOCATION_FIELDS.every((field) => !(field in report)));
}

export function isDay(value) {
  if (typeof value !== 'string' || !/^\d{4}-\d{2}-\d{2}$/.test(value)) return false;
  const date = new Date(`${value}T00:00:00Z`);
  return !Number.isNaN(date.getTime()) && date.toISOString().startsWith(value);
}

/** Failures in a daily report, as short codes such as "load_inbox failed google". Being offline is not one. */
export function failuresIn(report) {
  const found = [];
  for (const [task, outcomes] of Object.entries(report.tasks ?? {})) {
    for (const outcome of OUTCOMES_WITH_REASON) {
      for (const [reason, times] of Object.entries(outcomes[outcome] ?? {})) {
        if (times > 0 && reason !== 'offline') found.push(`${task} ${outcome} ${reason}`);
      }
    }
  }
  for (const code of Object.keys(report.google_status ?? {})) found.push(`google_status ${code}`);
  return found;
}
