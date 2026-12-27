# Problem report receiver

Receives the optional problem reports from Oumatjie, emails about new problems, and lists them on a
page that only the owner's computer can show. Why it exists and what it must never do:
`docs/DECISIONS.md`, "Problem reports".

**Only the test copy is deployed** (2026-12-27, see below). The live receiver needs the owner's approval.

| Part | What it does |
| --- | --- |
| `src/schema.js` | The complete list of what a report may hold. Anything else is refused |
| `src/ingest.js` | Public: sets up a phone, adds reports, deletes a phone's reports. Never shows any |
| `src/alerts.js` | Emails, and the hourly clean-up that deletes reports after 90 days |
| `src/dashboard.js` | Private: the problem list, setup codes, deleting. Never deployed: `npm run problems` shows it on the owner's computer |
| `migrations/` | The database |

`test/fixtures` holds example reports. The app's own tests read them too, so a change to a report has
to be made on both sides.

## Try it on this computer

Needs Node 22. In this folder:

```powershell
npm install
npm test
npm run local
```

`npm run local` starts an empty receiver on port 8790 and the problem list on
<http://localhost:8791>, without a sign-in. Emails are printed, not sent. To connect the emulator, put
this in `local.properties` at the top of the repository, and build a debug version:

```properties
oumatjie.report.url=http://10.0.2.2:8790
oumatjie.report.owner=Your first name
oumatjie.report.contact=Your full name, address and email
```

Only debug builds may use an unencrypted address, and only this one.

## Deploy

Use a personal Cloudflare account, never a work account, and stay on the free plan: the paid one keeps
database backups for 30 days, and the consent text promises 7. Alert emails need a
domain whose DNS is on Cloudflare.

1. Cloudflare's data processing agreement is part of its standard terms. Those terms do not name South
   African law, so have that settled before real reports are switched on.
2. Sign in with only the permissions this needs, as a separate profile for this folder:
   `npx wrangler auth create oumatjie --scopes account:read user:read zone:read workers:write workers_scripts:write workers_routes:write d1:write email_routing:write email_sending:write`,
   then `npx wrangler auth activate oumatjie .`. Cloudflare's page waits two minutes. Check which account it shows.
3. Create the database **in the EU**. This cannot be changed later:
   `npx wrangler d1 create oumatjie-reports --jurisdiction eu`. Put its id in `wrangler.ingest.jsonc` and
   `wrangler.problems.jsonc`.
4. `npx wrangler d1 migrations apply oumatjie-reports --remote -c wrangler.ingest.jsonc`
5. `npx wrangler email sending enable <domain>`, then
   `npx wrangler email routing addresses create <address>` for the address that receives alerts, and select the
   link Cloudflare sends there (the account's own address needs none). The free plan sends to verified
   addresses only.
6. Give the receiver its settings with `npx wrangler secret put <NAME> -c wrangler.ingest.jsonc`:
   `ALERT_TO` and `ALERT_FROM` (an address on the domain).
7. `npm run deploy`. This also creates the address named under `routes`.
8. In Cloudflare, turn off Web Analytics and Bot Fight Mode for the domain. The first measures visitors without
   being asked, and the second can block the app.
9. `npm run problems`, and open the address it prints. It uses the sign-in from step 2.
10. Build the app with the three `oumatjie.report.*` settings, make a setup code on the problem list, and
    enter it on the phone within ten minutes.
11. Check that alert emails arrive: `adb shell am crash com.oumatjie.app` on a test phone, then open the app.

## Test copy

`"env": { "test": … }` in both `wrangler.*.jsonc` files describes a second receiver and database, for made-up
reports only. Set it up with the same steps, adding `-e test`, on Cloudflare's own `workers.dev` address. Its
database is `oumatjie-reports-test`, and `npm run problems -- --test` lists what is in it. Then:

```powershell
node dev/remote-check.mjs https://oumatjie-reports-test.<account>.workers.dev basics
```

The other steps are `clear`, `alerts`, `before-hourly` and `after-hourly`. They delete everything in the test
database, and cannot reach the live one. `alerts` needs an empty database, and sends six real emails.

## Running it

- **A phone is lost, or she asks by phone to stop**: use the buttons on the problem list. "Stopped"
  refuses further reports; "Delete" also removes everything already sent.
- **After a deletion**, delete the alert emails yourself. Cloudflare's own database backups are gone within
  7 days.
- **Turning it all off**: first stop sharing on every phone. Then delete the Worker with
  `npx wrangler delete -c wrangler.ingest.jsonc`, and the reports themselves with `npx wrangler d1 delete oumatjie-reports`.
  Without the Worker nothing removes old reports, so do not leave the database behind.
