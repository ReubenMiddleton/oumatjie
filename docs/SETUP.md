# Development setup

## 1. Workstation

Install the latest stable Android Studio and accept its standard Android SDK setup. This project requires:

- Android Studio with its bundled JDK (JDK 17 or newer)
- Android SDK Platform 37 for compilation
- Android SDK Platform 36 for the current target
- Android SDK Build Tools 36
- Android SDK Platform Tools (`adb`)
- An API 28 or newer emulator, or a physical Android device with USB debugging

The Gradle wrapper will be committed to the repository, so a system-wide Gradle installation is not required.

## 2. First local build

Open the repository in Android Studio, allow Gradle sync to finish, then run:

```powershell
.\gradlew.bat testDebugUnitTest assembleDebug
```

The first build downloads dependencies from Google's Maven repository and Maven Central.

### Emulator and accessibility testing notes

Only needed for emulator or TalkBack work.

Oumatjie uses the existing `granify_test` AVD on a fixed serial. Other Android work on this machine uses `emulator-5554`; do not target it, change its launch, or pick a different Oumatjie port if 5558 is busy.

- Reserved target: console port `5558`, ADB port `5559`, serial `emulator-5558`.
- The AVD's system image is the API 36 Google APIs x86_64 image in the Bubblewrap Android SDK (`androidSdkPath` in `%USERPROFILE%\.bubblewrap\config.json`). The user-level `ANDROID_HOME` is a different SDK and does not contain that image. For the emulator process only, set `ANDROID_SDK_ROOT` and `ANDROID_HOME` to that Bubblewrap SDK and start its `emulator.exe`. Do not change those variables for the user or the machine.

```powershell
$bubblewrapSdk = (Get-Content "$env:USERPROFILE\.bubblewrap\config.json" | ConvertFrom-Json).androidSdkPath
$env:ANDROID_SDK_ROOT = $bubblewrapSdk
$env:ANDROID_HOME = $env:ANDROID_SDK_ROOT
& "$env:ANDROID_SDK_ROOT\emulator\emulator.exe" -avd granify_test -port 5558 -no-window -no-audio -no-boot-anim -gpu swiftshader_indirect
```

- Pass `-s emulator-5558` on every `adb` command. With one device attached, a bare `adb` command uses that device, which may be the work emulator. With both attached, bare `adb` errors with `more than one device/emulator`.
- Gradle install and connected tests honor process-local `ANDROID_SERIAL`. Set it to `emulator-5558` and run Gradle with `--no-daemon`, so a daemon started without the variable cannot install onto every attached device. If `emulator-5558` is offline, `:app:installDebug` fails with `Connected device with serial 'emulator-5558' not found!`. Do not pass `--serial` to `connectedDebugAndroidTest`: on Android Gradle Plugin 9.2.0 that option throws `UnsupportedOperationException` before tests run.

```powershell
$env:ANDROID_SERIAL = 'emulator-5558'
.\gradlew.bat --no-daemon :app:installDebug
.\gradlew.bat --no-daemon :app:connectedDebugAndroidTest
Remove-Item Env:ANDROID_SERIAL
```

- Stop only this emulator with `adb -s emulator-5558 emu kill`. Do not use bare `adb emu kill`. Do not run `adb kill-server`; the server on port 5037 is shared with the work emulator.
- App state persists between runs. Known senders stay in DataStore, so first-contact behaviour only appears on a fresh install. Reset with `adb -s emulator-5558 shell pm clear com.oumatjie.app`.
- Screenshots: in PowerShell, `adb -s emulator-5558 exec-out screencap -p > file.png` corrupts the PNG. Use `adb -s emulator-5558 shell screencap -p //sdcard/s.png` then `adb -s emulator-5558 pull //sdcard/s.png`.
- To tap reliably, `adb -s emulator-5558 shell uiautomator dump //sdcard/dump.xml`, then `adb -s emulator-5558 pull //sdcard/dump.xml`, and tap the midpoint of the target's `bounds`. The doubled leading slash stops Git Bash rewriting device paths.
- TalkBack: `adb -s emulator-5558 shell input tap` bypasses touch exploration, release TalkBack doesn't log what it speaks, and `uiautomator dump` doesn't expose headings. Assert heading semantics with an instrumented Compose test instead.

## 3. Google Cloud project (needed for real Gmail)

The demo inbox does not need credentials, and the app always offers it as a fallback. Before
connecting a real Gmail account:

1. Create separate Google Cloud projects for development and production.
2. Enable the Gmail API in the development project.
3. Configure the OAuth consent screen for an external application.
4. Add developer accounts as test users during development.
5. Create an Android OAuth client for package `com.oumatjie.app` (the app's `applicationId` —
   see `app/build.gradle.kts`; this is deliberately different from the `com.granify.app` Kotlin
   package/namespace used internally, see docs/DECISIONS.md).
6. Register both debug and release signing-certificate SHA-1 fingerprints.

That's it — nothing to paste into the app. `auth/GoogleAuthManager` calls Google Play
services' Authorization API (`Identity.getAuthorizationClient`), which is matched to your
Cloud project by package name and signing certificate alone, so there is no client ID or
secret to store anywhere in this repository.

Oumatjie requests `gmail.readonly` and `gmail.modify` together at sign-in — both are already
used (readonly for reading mail, modify for mark-as-read and Trash), so there is nothing
gained by splitting the request. If a future feature needs a *new* scope, request it there,
not here.

Never request a user's Gmail password. Never put an OAuth client secret in the APK; an Android OAuth client is identified using the package and signing certificate.

To print the debug certificate fingerprint after Gradle is available:

```powershell
.\gradlew.bat signingReport
```

### Problem reports (optional)

A build offers problem reports only when all three of these are in `local.properties`, which is never
committed. Without them the feature is invisible. `receiver/README.md` explains the other side.

```properties
oumatjie.report.url=https://...
oumatjie.report.owner=First name, as she knows it
oumatjie.report.contact=Full name, address and email
```

## 4. Integration status

Implemented against the real Gmail API and **run end-to-end on an emulator** (not just
compiled — see docs/DECISIONS.md for exactly what that testing found, including two crashes
it's how they were caught), ready to try for real as soon as section 3 above is done:

- Sign-in through `AuthorizationClient` (`auth/GoogleAuthManager.kt`) — verified as far as
  reaching the real Google account picker and handling a cancelled/no-account result
  gracefully; not yet verified with a real granted account, since that needs section 3.
- Inbox and message reading (`data/gmail/GmailMailRepository.kt`) — verified against the demo
  repository and unit tests against fakes; **not** yet run against a real Gmail account (see
  below).
- Mark as read and move to Trash, both with a confirmation dialog — verified end-to-end in the
  demo inbox, including the Trash snackbar and the read-state color change.
- Attachment download into the app cache, deleted automatically on next launch and when the
  viewer closes (`data/attachments/`) — verified end-to-end in the demo inbox.
- In-app PDF viewing with the library's own password prompt (`pdf/PdfViewerActivity.kt`) —
  verified opening a real PDF end-to-end; the library's password prompt itself has not been
  exercised (the bundled demo PDF isn't encrypted), and a floating edit/annotate button from
  the library's toolbox could not be hidden — see docs/DECISIONS.md, "Known limitation".
- An in-app text size setting, independent of Gmail (`data/settings/`) — verified all three
  sizes render without clipping on both the inbox and Settings screens.

Deliberately not built yet, because no feature needs them:

- Archive (README and the product principles only call for mark-read and Trash)
- Reply/compose (needs a send scope, which docs/PRODUCT_PRINCIPLES.md says to add only once
  reply functionality exists)
- Inbox pagination past the first page (`GmailMailRepository` requests the most recent 25
  messages)

**Still not exercised against a real inbox at all** — everything above involving
`data/gmail/GmailMailRepository` was verified either against the demo repository or unit tests
against hand-written fakes (`GmailMailRepositoryTest`, `MimePayloadParsingTest`), because there
is still no configured Google Cloud project. Once section 3 is done, expect a first pass of
real-account testing: confirm token refresh behaves over a longer session, confirm HTML-only
emails render acceptably once stripped to plain text, and confirm the Trash/mark-read calls
behave the same way against real Gmail data as they did against the fakes.

## 5. Play Store preparation (later)

Before a public release, plan for:

- Google OAuth brand and restricted-scope verification
- A public privacy policy and data-deletion instructions
- Play Console Data safety declarations
- Accessibility testing with TalkBack, large fonts, display scaling, and Accessibility Scanner
- Closed testing with older adults using different devices and Android versions
- A documented retention policy for email bodies and attachments
- A production signing key stored outside this repository
