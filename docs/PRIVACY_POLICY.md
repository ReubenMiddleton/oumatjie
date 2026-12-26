# Oumatjie Privacy Policy

**Last updated: December 26, 2026**

This is the privacy policy for Oumatjie, an Android email app for reading Gmail. It's written in
the same plain language the app itself uses — if a sentence here wouldn't make sense read aloud
to the person the app is built for, it needs rewriting. This document is a draft prepared for
publication at oumatjie.com and has not yet had a lawyer's review; see the note at the end before
publishing it or submitting it as part of a Google OAuth verification or Play Console listing.

## The short version

Oumatjie reads your Gmail so you can read it back, in a simpler screen. Your mail never passes
through a server of ours. Your device
talks directly to Google's Gmail service, and, only if you turn the feature on yourself and add
your own API key, directly to Anthropic (the company behind Claude) to check a message you've
opened for scam signals or to summarize it. If you agree to it, Oumatjie also
sends short problem reports that never contain anything from your mail. Oumatjie does not show ads,
does not use advertising or tracking software, and does not sell your data.

## What Oumatjie can see

When you choose "Continue with Google," Oumatjie asks Google for permission to read your Gmail
(the `gmail.readonly` scope) and to make two specific changes to it (the `gmail.modify` scope):
marking a message as read, and moving a message to Trash. It never asks for permission to send
mail, and it never sees or asks for your Google account password — sign-in happens entirely
through Google's own account picker, using Android's built-in Google Play services
authorization, the same mechanism many other Android apps use to connect a Google account
without ever handling a password directly.

Once you're signed in, Oumatjie can read your inbox, the text and any attached documents of
messages you open, and can mark messages read or move them to Trash on your instruction. It does
not read Sent mail, Drafts, or any other Gmail label beyond what's needed to show your inbox and
the messages in it.

## Where your data goes

**Google.** Every request Oumatjie makes for your mail goes directly from your device to
Google's Gmail API, using the sign-in described above. No server of ours sees this traffic.

**Anthropic — only if you turn this on.** Oumatjie can optionally check an open message for scam
signals, or summarize it, using Anthropic's Claude AI. This is off by default and stays off
until you explicitly turn it on in Settings and add your own Anthropic API key. Turning it on
shows a one-time plain-language explanation of exactly what happens: when you open a message (for
the scam check) or tap "Summarize this," the text of that one message is sent to Anthropic.
Oumatjie never sends your whole inbox, never sends a message you haven't opened, and never sends
anything at all unless you've turned this feature on. If you haven't added an API key,
summaries use a clearly-labelled offline demo instead, and the scam check stays off entirely
(it never uses a fake substitute — see the "how we handle AI" note below). Anthropic's own
handling of API traffic is governed by Anthropic's own commercial terms, not by a free-tier
consumer product's terms; that's a deliberate choice explained further down.

**The person who looks after your Oumatjie — only if you agree.** Some versions of Oumatjie are set up
so that one named person, such as a family member, can find and fix problems. If yours is, Oumatjie asks
you once, and shares nothing unless you say yes and enter a setup code from that person.

- *What is sent*: one short report for each day you use the app, and one straight away after a problem. It
  holds the date, how often the app was opened, stopped or was slow, how often signing in, getting mail,
  opening messages and opening documents worked, a short reason when they did not, the versions of
  Oumatjie and Android, whether the phone is almost full, and a random number for your phone. After a crash
  it also says where in the app's own code it happened, unless a message was open.
- *What is never sent*: anything from your emails, who wrote to you, your documents, your address, your
  password, or pictures of your screen.
- *Where it goes*: to a database in the European Union run by Cloudflare, an American company, which may
  handle it in other countries on the way. Alerts, which say only what kind of problem there was, go to that
  person by email.
- *How long*: reports are deleted after 90 days, and from backups within 7 more. The dates you agreed and
  stopped are kept for one year after you stop.

**Nobody else.** Oumatjie has no advertising network and no third-party analytics or tracking software.

## What Oumatjie stores, and where

Apart from problem reports, if you agreed to them, everything Oumatjie stores lives on your device:

- Your text size preference, whether AI features are turned on, and (if you've added one) your
  Anthropic API key — stored locally using Android's DataStore, never transmitted anywhere except
  that the API key is used to authenticate your own requests directly to Anthropic when you use
  an AI feature.
- A list of sender addresses whose mail you have opened, used only to show a "This is the first
  email you have opened in Oumatjie from this email address" note on mail from anyone else. This list
  never leaves your device.
- Documents you open from an email are downloaded to a temporary cache on your device so they can
  be viewed, and are deleted automatically when you close the document viewer, when you sign out, and the
  next time you open the app.
- The address of the Google account you signed in with, so re-opening the app can reconnect to that
  same account without asking you to sign in again. This is not your Google password or an access
  token, and it is deleted when you sign out.

- If you agreed to problem reports: the counts for the current day, reports waiting to be sent (for at most
  14 days), and the last one that was sent. They are erased when you stop sharing.

None of this is sent to us, except the problem reports you agreed to.

## How we handle AI features responsibly

Anthropic was chosen deliberately over some other providers specifically because its API terms
do not use customer prompts to train models by default, unlike some providers' free consumer
tiers — and real email content, including messages from people you know, is not something this
app is willing to risk that with. If you turn AI features on, you're sending message text to
Anthropic under Anthropic's own API terms (not a free consumer product's terms); you can review
those at [anthropic.com](https://www.anthropic.com) before deciding whether to enable this
feature. The scam-check feature specifically never uses a fake or heuristic substitute when no
real AI provider is configured — it simply stays off, rather than giving you a false sense that
messages are being checked when they aren't.

## Your choices

- **Turn AI features off** (or never turn them on) in Settings at any time — the app works
  fully without them, using only Google's Gmail service.
- **Revoke Oumatjie's access to your Google account** at any time from your Google Account's
  [connected apps & sites](https://myaccount.google.com/connections) settings. This immediately
  stops Oumatjie from being able to read your mail.
- **Stop problem reports**, or stop and delete the ones already sent, in Settings at any time. The app works
  the same without them. You may also ask that person to show you your reports or correct them.
- **Delete everything Oumatjie has stored locally** by clearing the app's storage or uninstalling
  it from Android's Settings → Apps. If you shared problem reports, choose "Stop and
  delete reports" first: removing the app cannot delete what was already sent, which otherwise goes after
  90 days.

## Children's privacy

Oumatjie is not directed at children and is not knowingly used to collect information from
anyone under 13. It's built for older adults who find typical email apps hard to use, but nothing
about sign-in or data handling is age-gated beyond what Google's own account and OAuth
requirements already enforce.

## Changes to this policy

If this policy changes in a way that meaningfully affects what data is collected or how it's
used, the "Last updated" date above will change and, where practical, the app will surface that
change the next time AI features or sign-in are touched — the same plain-language-disclosure
approach already used for turning AI features on in the first place.

## Contact

Questions about this policy or about your data can be sent to the contact address listed on
oumatjie.com.

---

*Drafting note (remove before publishing): problem reports were added on 2026-12-26 from `sharing/` and
`receiver/`, which are not deployed yet. The rest of this policy was drafted from the app's actual,
verified behavior as of 2026-08-24 — the OAuth scopes requested (`auth/GmailScopes.kt`), the
absence of any third-party analytics/crash-reporting SDK (checked against `app/build.gradle.kts` and
`AndroidManifest.xml` directly), what's stored locally (`data/settings/`, `data/senders/`,
`session/`), and the AI disclosure text already shown in-app (`ui/settings/SettingsScreen.kt`).
It has not been reviewed by a lawyer. Before this is published at oumatjie.com or submitted as
part of a Google OAuth restricted-scope verification or a Play Console Data Safety form, it's
worth a real legal review — this document is a solid, accurate starting point, not a substitute
for one. See `docs/NEEDS_YOUR_INPUT.md` for how this fits into the rest of Play Store prep.*
