// Runs the receiver and the problem list on this computer, to try the app against. Nothing here is
// ever deployed: the problem list has no sign-in, and emails are only printed.
import { handle } from '../src/dashboard.js';
import ingest from '../src/ingest.js';
import { emptyDatabase } from '../test/support.js';
import { serve } from './serve.mjs';

const REPORTS_PORT = 8790;
const PROBLEMS_PORT = 8791;

const { DB } = await emptyDatabase();
const env = {
  DB,
  EMAIL: { send: async ({ subject, text }) => console.log(`EMAIL ${subject}\n${text}`) },
  ALERT_TO: 'developer@example.com',
  ALERT_FROM: 'alerts@example.com',
};

serve(REPORTS_PORT, [`localhost:${REPORTS_PORT}`, `10.0.2.2:${REPORTS_PORT}`], (request) => ingest.fetch(request, env));
serve(PROBLEMS_PORT, [`localhost:${PROBLEMS_PORT}`], (request) => handle(request, env, Date.now()));
console.log(`Receiver on http://localhost:${REPORTS_PORT}, problem list on http://localhost:${PROBLEMS_PORT}`);
