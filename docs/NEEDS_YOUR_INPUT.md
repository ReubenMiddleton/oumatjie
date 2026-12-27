# Needs your input

A running queue of points where autonomous work hit something that genuinely needs the
project owner's decision, credentials, account access, or subjective judgment call — not
something to guess at. When work is paused for one of these, it's logged here with enough
context to resume immediately once it's resolved, and work continues elsewhere rather than
stalling. Newest first within each section.

## How to read this file

- **Blocked** — real work is ready to proceed the moment this is resolved; nothing else is
  waiting behind it structurally.
- **Resolved** — kept for history with the date and what was decided, not deleted, so the
  reasoning trail survives.

## Blocked

### Turning on problem reports (2026-12-26)
The app and the receiver work, tested with made-up reports on a test copy on Cloudflare. The live receiver is
not deployed, and a build without the settings below offers nothing.
**To resolve**, in this order:
1. Done 2026-12-27: a personal Cloudflare account (free plan), with the DNS of `oumatjie.com` on it. Still to
   approve: deploying the live receiver. Steps: `receiver/README.md`.
2. The name, address and contact details to show her. The law expects them. They go in `local.properties`,
   not in this repository.
3. A short opinion from a South African lawyer on the consent text and on storing the reports abroad. Advised
   before she uses it, essential before anyone outside the family does.
   Ask them also: whether Cloudflare's standard terms are enough as the written contract the law requires,
   since they name European, UK, Swiss and Californian law but not South African; whether the exemption for
   purely personal or household activity (section 6) covers a family release, whether you must register as
   an information officer (section 55), and which complaints address to show. The Regulator's complaints
   page now points to its online portal and does not list the email address that "More about this" gives.

### Merge of `recovery/auth-session` (2026-12-26)
The branch is on GitHub up to `7c56f31`, which adds problem reports. `main` is unchanged.
**To resolve**: say when to push anything newer, and when to open a pull request to `main`.

### OkHttp 4 → 5: your call whether to defer (Dependabot #9, still open — 2026-08-25)
The other nine Dependabot PRs were tested and merged this session. This one was tested too and
**does build clean** — debug, release/R8, and all 52 tests pass — but was deliberately left
unmerged, and that's a judgement call worth your sign-off rather than mine.

The short version: `app/build.gradle.kts` deliberately pins OkHttp to what `retrofit:3.0.0`
declares, and that pin is still correct (verified against Retrofit's POM on Maven Central;
3.0.0 is the newest Retrofit and it declares OkHttp 4.12.0). Every test in this repo uses fakes,
so a green build says the code *compiles* against OkHttp 5 and nothing about how Retrofit
behaves on it at runtime. Since the Gmail integration has never once run against a live account,
merging now would put two untested things — your never-executed networking code and an untested
library pairing — into the same first live test, with no way to tell which broke it.

**Recommendation**: leave it until Gmail works for real on the current pairing, then bump and
re-verify against the same account. No security advisory against 4.12.0 makes this urgent. Full
reasoning in `docs/DECISIONS.md`'s "Dependabot's nine safe bumps merged" entry. **To resolve**:
tell me to merge it anyway if you'd rather stay current, or leave the PR open until Gmail is
verified — either is defensible, I just didn't want to silently overrule a documented decision.

### AI provider API key (updated 2026-08-24 — plumbing now built, just needs your key)
Scam/phishing detection and summarization (see [`docs/AI_ASSISTANT.md`](AI_ASSISTANT.md)) are
now fully implemented and wired up to call Anthropic's Claude Haiku 4.5 — the only thing missing
is your own API key. Both features stay completely off until you add one: with AI features off
(the default), the app behaves exactly like it did before this work existed. **To resolve**: get
an API key from [console.anthropic.com](https://console.anthropic.com) (Anthropic Claude was
chosen over Gemini specifically because Gemini's free tier may train on prompts and this is real
email content — see AI_ASSISTANT.md's "Provider recommendation" for the full reasoning), then
open the app's Settings screen, turn on "AI features" (you'll see a one-time plain-language
disclosure of what gets sent and to whom), and paste the key into the "Anthropic API key" field.
Realistic personal-scale cost is well under $1/month (see ROADMAP.md's pricing research). Without
a key, summarization still works using a clearly-labelled offline demo; the scam checker stays
off entirely rather than pretending to check with a fake heuristic (see DECISIONS.md for why that
one specifically doesn't get a demo fallback).

Calendar-aware reading, AI-flagged notifications, categorization, and the chat panel (features
5–8 in AI_ASSISTANT.md) are separate, larger pieces of work not touched this session — still
fully blocked/unbuilt, not just waiting on a key.

### Google Cloud project for real Gmail access
**Update 2026-12-26**: a development Google Cloud project and a dedicated Gmail test account exist, and
sign-in and Gmail work with them. **Still open**: the project's publishing status. While it is in
Testing, Google may end access after a week. The rest of this entry is the original note.

No Google Cloud project, OAuth consent screen, or registered Android OAuth client exists yet
(`docs/SETUP.md` §3). Nothing Gmail-shaped can be exercised against a real inbox until this
exists — it's been verified only against the offline demo inbox and hand-written fakes so far.
This requires the project owner's own Google account and Cloud console access; it can't be done
on their behalf. **To resolve**: work through `docs/SETUP.md` §3's checklist — note the OAuth
client should now be registered for package `com.oumatjie.app` (the app's `applicationId` as of
the 2026-08-24 Granify→Oumatjie rename), not `com.granify.app`; see SETUP.md §3 step 5 and
`docs/DECISIONS.md`'s rename entry for why those are two different, both-correct values.

### Play Store submission (updated 2026-08-24 — checklist ready, several steps need your accounts)
`docs/PLAY_STORE_READINESS.md` (new this session) lays out the full path to a public listing.
Two items on it specifically need the project owner and have long, unpredictable lead times worth
starting early rather than saving for last: **registering a Google Play Developer account**
(identity/organization verification can take days to weeks) and **the OAuth restricted-scope
verification + CASA security assessment** that `gmail.readonly`/`gmail.modify` both trigger
(routinely the longest step in Play Store prep for any Gmail-touching app, independent of the
app's own readiness). Separately, `docs/PRIVACY_POLICY.md` is a drafted, code-accurate first
pass written for oumatjie.com, but has not had a real legal review — that review, and then
actually hosting it live at a stable oumatjie.com URL, is real work only the project owner can
do or commission. **To resolve**: no single action closes this out — work through
`docs/PLAY_STORE_READINESS.md`'s "Suggested order" section, starting with Play Developer account
registration in parallel with finishing `docs/SETUP.md` §3.

## Resolved

### Static-analysis debt from the attachment-caching commit (raised 2026-12-01, resolved 2026-12-22)
The owner asked for baselines not to be regenerated to hide findings. Every finding was fixed in
code instead, and `./gradlew detekt ktlintCheck` passes with both baseline files unchanged.

### Android `cmdline-tools` install, to build `compileSdk = 37` locally (raised and resolved 2026-08-25)
Raised because local builds needed `compileSdk` temporarily lowered to 36 — this machine's SDK
only had the deprecated `tools/bin/sdkmanager`, which cannot see modern packages. **Resolved the
same session**: the project owner approved the download, `cmdline-tools` 23.0 was installed
(SHA-1 verified against Google's manifest before extracting) along with `platforms;android-37.0`,
and `./gradlew testDebugUnitTest assembleDebug` against the committed `compileSdk = 37` is now
**BUILD SUCCESSFUL, 52 tests, 0 failures**. The edit-and-revert workaround is retired. The open
question about whether an `android-37.0-ext19` package was needed is answered: it isn't —
`platforms;android-37.0` satisfies it. See `docs/DECISIONS.md` and `AGENTS.md` for the new CLI's
two gotchas (`ANDROID_HOME` must be set; it exits nonzero after succeeding).

### LICENSE choice — Apache 2.0 confirmed and committed (resolved 2026-08-25)
The project owner confirmed Apache 2.0. The drafted `LICENSE` file (which had been sitting
untracked, leaving the public repo with no licence at all) is now committed and pushed; GitHub
reports `"license": "Apache-2.0"` on the repo. The separate "public repo has NO license" entry
raised earlier the same session is closed by this.

### GitHub repo + Actions setup (resolved 2026-08-25)
The project owner ran all four account-side steps: `git init`/commit, `gh auth login` as their
personal account, `gh repo create oumatjie --private --source=. --remote=origin --push` (repo now
live at `https://github.com/ReubenMiddleton/oumatjie`), installed the Claude GitHub App scoped to
just this repo, and added `CLAUDE_CODE_OAUTH_TOKEN` as a repository secret. The three workflow
files (`ci.yml`, `claude.yml`, `claude-ci-watch.yml`) are live. The repo's very first CI run
immediately found a real bug — see `docs/DECISIONS.md`'s "First real CI run found a real bug
hand-review missed" — which is itself the clearest possible confirmation this was worth setting
up. See `docs/DECISIONS.md`'s "CI/CD and autonomous GitHub Action set up" entry for the full
setup reasoning.
