// Runs the receiver and the problem list on this computer, to try the app against. Nothing here is
// ever deployed: the problem list has no sign-in, and emails are only printed.
import { createServer } from 'node:http';
import { handle } from '../src/dashboard.js';
import ingest from '../src/ingest.js';
import { emptyDatabase } from '../test/support.js';

const REPORTS_PORT = 8790;
const PROBLEMS_PORT = 8791;

const { DB } = await emptyDatabase();
const env = {
  DB,
  EMAIL: { send: async ({ subject, text }) => console.log(`EMAIL ${subject}\n${text}`) },
  ALERT_TO: 'developer@example.com',
  ALERT_FROM: 'alerts@example.com',
  DASHBOARD_URL: `http://localhost:${PROBLEMS_PORT}`,
};

function serve(port, answer) {
  createServer(async (incoming, outgoing) => {
    const chunks = [];
    for await (const chunk of incoming) chunks.push(chunk);
    const request = new Request(`http://localhost:${port}${incoming.url}`, {
      method: incoming.method,
      headers: incoming.headers,
      body: chunks.length > 0 ? Buffer.concat(chunks) : undefined,
    });
    const response = await answer(request);
    console.log(`${incoming.method} ${incoming.url} ${response.status}`);
    outgoing.writeHead(response.status, Object.fromEntries(response.headers));
    outgoing.end(Buffer.from(await response.arrayBuffer()));
    // This computer only. The emulator reaches it as 10.0.2.2.
  }).listen(port, '127.0.0.1');
}

serve(REPORTS_PORT, (request) => ingest.fetch(request, env));
serve(PROBLEMS_PORT, (request) => handle(request, env, Date.now()));
console.log(`Receiver on http://localhost:${REPORTS_PORT}, problem list on http://localhost:${PROBLEMS_PORT}`);
