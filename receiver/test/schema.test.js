import assert from 'node:assert/strict';
import { test } from 'node:test';
import { failuresIn, isAllowedReport } from '../src/schema.js';
import { fixture, fixtures } from './support.js';

for (const { name, report } of fixtures('allowed')) {
  test(`accepts ${name}`, () => assert.equal(isAllowedReport(report), true));
}

for (const { name, report } of fixtures('refused')) {
  test(`refuses ${name}`, () => assert.equal(isAllowedReport(report), false));
}

test('names inherited from every object are not known fields', () => {
  assert.equal(isAllowedReport({ ...fixture('daily-busy'), constructor: 'x' }), false);
  assert.equal(isAllowedReport({ ...fixture('daily-busy'), tasks: { toString: { ok: 1 } } }), false);
});

test('being offline is not a failure worth an alert', () => {
  assert.deepEqual(failuresIn(fixture('daily-busy')), ['load_inbox incomplete google', 'google_status 503']);
});
