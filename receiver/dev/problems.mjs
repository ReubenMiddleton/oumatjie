// Shows the problem list on this computer, from the database on Cloudflare. It needs your own Cloudflare
// sign-in (README.md), and nothing it shows is ever on the internet. `--test` opens the test copy.
import { fileURLToPath } from 'node:url';
import { getPlatformProxy } from 'wrangler';
import { handle } from '../src/dashboard.js';
import { serve } from './serve.mjs';

const PORT = 8792;
const isTest = process.argv.includes('--test');

const { env } = await getPlatformProxy({
  configPath: fileURLToPath(new URL('../wrangler.problems.jsonc', import.meta.url)),
  environment: isTest ? 'test' : undefined,
  persist: false,
});
serve(PORT, [`localhost:${PORT}`], (request) => handle(request, env, Date.now()));
console.log(`Problem list${isTest ? ' of the test copy' : ''} on http://localhost:${PORT}. Ctrl+C closes it.`);
