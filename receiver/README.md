# Problem report receiver

Receives the optional problem reports from Oumatjie, emails about new problems, and lists them on a
private page. Why it exists and what it must never do: `docs/DECISIONS.md`, "Problem reports".

**Nothing here is deployed yet.** Deploying needs the owner's approval and accounts (see below).

| Part | What it does |
| --- | --- |
| `src/schema.js` | The complete list of what a report may hold. Anything else is refused |
| `src/ingest.js` | Public: sets up a phone, adds reports, deletes a phone's reports. Never shows any |
| `src/alerts.js` | Emails, and the hourly clean-up that deletes reports after 90 days |
| `src/dashboard.js` | Private: the problem list, setup codes, deleting. Behind Cloudflare Access |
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

1. Accept Cloudflare's data processing agreement for the account. The consent text relies on it.
2. Create the database **in the EU**. This cannot be changed later:
   `npx wrangler d1 create oumatjie-reports --jurisdiction eu`. Put its id in both `wrangler.*.jsonc` files.
3. `npx wrangler d1 migrations apply oumatjie-reports --remote -c wrangler.ingest.jsonc`
4. In Cloudflare, turn on Email Routing for the domain and verify the address that receives alerts.
5. Give the receiver its settings with `npx wrangler secret put <NAME> -c wrangler.ingest.jsonc`:
   `ALERT_TO`, `ALERT_FROM` (an address on the domain) and `DASHBOARD_URL`.
6. `npm run deploy`. The problem list refuses everybody until the next step is done.
7. In Cloudflare, open the `oumatjie-problems` Worker, turn on Cloudflare Access for its address under
   Domains, and allow only the owner. Then, with `-c wrangler.dashboard.jsonc`: `ACCESS_TEAM` (the part before
   `.cloudflareaccess.com`), `ACCESS_AUD` (the application's audience tag) and `ACCESS_EMAIL`. Without all
   three the page refuses everybody. `LATEST_APP` is optional: the newest version, to spot an old one.
8. Open the problem list in a private window and check that it asks for a sign-in.
9. Build the app with the three `oumatjie.report.*` settings, make a setup code on the problem list, and
   enter it on the phone within ten minutes.
10. Check that alert emails arrive: `adb shell am crash com.oumatjie.app` on a test phone, then open the app.

## Running it

- **A phone is lost, or she asks by phone to stop**: use the buttons on the problem list. "Stopped"
  refuses further reports; "Delete" also removes everything already sent.
- **After a deletion**, delete the alert emails yourself. Cloudflare's own database backups are gone within
  7 days.
- **Turning it all off**: first stop sharing on every phone. Then delete both Workers with
  `npx wrangler delete -c ...`, and the reports themselves with `npx wrangler d1 delete oumatjie-reports`.
  Without the Workers nothing removes old reports, so do not leave the database behind.
