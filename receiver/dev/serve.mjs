import { createServer } from 'node:http';

/** Answers on this computer only. The emulator reaches it as 10.0.2.2. */
export function serve(port, hosts, answer) {
  createServer(async (incoming, outgoing) => {
    // A website can point its own name at this computer, and could then read the page through the browser.
    if (!hosts.includes(incoming.headers.host)) {
      outgoing.writeHead(403).end();
      return;
    }
    try {
      const chunks = [];
      for await (const chunk of incoming) chunks.push(chunk);
      const response = await answer(new Request(`http://localhost:${port}${incoming.url}`, {
        method: incoming.method,
        headers: incoming.headers,
        body: chunks.length > 0 ? Buffer.concat(chunks) : undefined,
      }));
      console.log(`${incoming.method} ${incoming.url} ${response.status}`);
      outgoing.writeHead(response.status, Object.fromEntries(response.headers));
      outgoing.end(Buffer.from(await response.arrayBuffer()));
    } catch (error) {
      console.error(error);
      if (!outgoing.headersSent) outgoing.writeHead(500);
      outgoing.end();
    }
  }).listen(port, '127.0.0.1');
}
