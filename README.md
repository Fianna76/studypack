# StudyPack

A small, offline Android app for revising modules. It imports two kinds of file:

1. **Question packs** (`.studypack.json`): single-answer multiple-choice questions grouped by
   module and topic, with explanations, model answers and "say it" lines.
2. **Notes PDFs**: consolidated overview notes for a module or topic.

It runs quizzes from the packs, opens the PDFs, and can speed-read the notes word by word
(RSVP). It works offline. The one optional exception is **Drive sync**, which keeps it in step
with a Google Drive folder through a relay you set up yourself. It is off until you fill it in,
and there are no accounts.

<p>
  <img src="docs/screenshots/library.png" width="200" alt="Library of modules with pack, notes and question counts and the last score">
  <img src="docs/screenshots/setup.png" width="200" alt="Quiz setup with exam lengths, topic chips and the exam conditions switch">
  <img src="docs/screenshots/quiz_tutor.png" width="200" alt="Tutor mode after a wrong answer: green and red options, explanation and say-it box">
  <img src="docs/screenshots/quiz_latex.png" width="200" alt="A calculation question with LaTeX formulas in the prompt and a display formula in the explanation">
  <img src="docs/screenshots/results.png" width="200" alt="Results with a percentage, verdict and score per topic">
  <img src="docs/screenshots/rsvp_dark.png" width="200" alt="Speed reading a notes PDF in dark theme">
</p>

The full plan this app follows is in [`docs/SCOPE.md`](docs/SCOPE.md).

**Desktop version:** [`desktop/`](desktop/) has StudyPack for Windows, macOS and Linux. It offers the same quizzes,
notes viewer, speed reader and Drive sync, in a small [Tauri](https://tauri.app) app of a few MB that uses the system's
own webview.

## Features

- **Import** packs and PDFs from the phone, Downloads, Google Drive or OneDrive: the
  **Import** button (several files at once), "Open with StudyPack" or "Share to StudyPack".
  Files are identified by their first bytes, so a `.json` sent as `application/octet-stream`
  still imports. Packs and PDFs are copied into the app, so they keep working if the
  original is deleted.
- **Library by module.** Each module shows its notes and question packs side by side, with
  question counts and the last and best scores.
- **Delete what you no longer need.** A pack or notes PDF from its ⋮ menu (or a long-press) on
  the module screen; a whole module from its card in the library or the module screen's menu.
  Deleting asks first and takes the answer history and quiz scores with it, so a re-import
  starts fresh. The original files on your phone or drive are never touched.
- **Quizzes** that behave like the web quiz:
  - questions shuffled, answer options shuffled;
  - picks spread across topics (a stratified round-robin), so a short exam still covers every topic;
  - length: a **slider** from 1 question to every question the topics leave (20 to start with), plus
    **My weak spots** (the most-missed questions, worst first);
  - topic chips with counts, and a **Demo-asked only** chip when a pack tags questions `demo-asked`;
    **Deselect all** to pick one or two topics, and **Clear filters** to switch everything back on;
  - **the filters are kept**: topics switched off, Demo-asked only and the slider's number stay as you left them
    for that pack or module, whether the quiz was started, cancelled or the app closed;
  - **tutor mode** (the answer, model answer, explanation and say-it box after each question)
    or **exam conditions** (change your answer until Next, feedback only at the end);
  - **diagrams** with a question or as its answers, with parts highlighted or hidden
    ("what goes in the masked block?"), drawn in theme colours and zoomable full screen;
  - **calculation variants**: questions sharing a `variantGroup` fill one slot, with a
    different instance (different numbers) each session;
  - **Don't know**: skip a question instead of guessing. It is marked for revision, apart from
    wrong answers (it never counts towards weak spots). Tutor mode shows the answer and
    explanation; exam mode moves on. Marked questions stay marked until answered right, are
    counted on their pack ("3 marked for revision"), and have their own quiz length,
    **Marked for revision**;
  - results with a verdict (≥ 85 % Demo-ready, ≥ 65 % Nearly there), a score per topic
    (worst first), wrong and skipped counted separately, a review of misses and of skipped
    questions, and **Retry missed** and **Retry skipped**;
  - sessions survive rotation and the app being killed in the background.
- **History on the device** per question (times seen, times wrong, last seen), using the web
  quiz's weak-spot rule. Re-importing a newer version of a pack keeps history for question
  IDs that did not change.
- **Notes viewer** with page swiping, pinch zoom (double-tap to toggle), a page indicator,
  go to page, and the last page remembered. **The contents page is clickable**: tap an entry to
  scroll to its section's heading (the PDF's own links work too). **Open in another app** hands the PDF to any
  other viewer.
- **Speed reading** (secondary tool): read a notes PDF with RSVP, the reader from SpeedRead.
  Words flash at a fixed point, aligned on their optimal recognition point (the red letter).
  - **Sections**: the notes are split at their headings, found from the contents page (or the
    PDF's bookmarks, or numbered headings). Pick one from the sections sheet, or jump with
    previous/next section; reading runs on from one section to the next.
  - **Skips the title page, contents and sources.** Overview notes all share the study-pack
    builder's layout, so reading starts at section 1 and stops before the Sources list.
    Skipped parts stay in the sections sheet (dimmed) if you want them.
  - **Speed**: a slider across 100–1,000 wpm in 25 wpm steps, plus − and + for single steps,
    adjustable while reading.
  - **Show as text**: scroll the section as ordinary text and tap any word to continue from it.
  - Tap the middle to play or pause, left or right to jump a sentence; a position slider within
    the section; progress and time left; the screen stays on while reading. The exact word is
    remembered, and the notes viewer opens at the page you reached.
- **LaTeX formulas** in questions, answers, explanations, model answers and say-it lines:
  `$…$` inline, `$$…$$` on a line of their own (see *Formulas* below). They are drawn natively
  and offline, follow the theme's text colour, and are read aloud as plain text by screen readers.
- **Play together** (group game, Kahoot-style): on the quiz setup screen, tap **Play together**. Everyone on the
  same Wi-Fi joins from their own phone's browser by scanning the QR code, and on eduroam or any other network they
  join an online room by its code (once the [relay](relay/README.md) is deployed). **Join a game** in the app plays
  someone else's game inside the app, and **Leave** takes you out, ready for the next one. The lobby lasts: the host
  picks **Play another quiz** (or **Change quiz** in the lobby, or **Queue next quiz** mid-game) and its lobby opens
  with everyone still in, so nobody joins again. Everyone votes on each
  question. The first player to join is the host and can run the game from their phone: start, reveal, next, end,
  and hand the role to someone else. Each step moves on by itself after 30 s. The reveal shows the right answer, each
  option's votes and the group's choice. There are points for speed and streaks, a leaderboard, a podium, and a
  review of every question with its answer and explanation at the end. No app or internet is needed to play. See
  [`docs/GROUP_GAME.md`](docs/GROUP_GAME.md).
- **Quiz alarms**: alarms that won't turn off until you answer questions from your packs (the ⏰ button in the
  library). See *Quiz alarms* below.
- **Drive sync** (optional): packs and notes PDFs dropped into a Google Drive folder's `packs/`
  appear in the app by themselves, and the app saves its progress to that folder. See
  *Drive sync* below.
- **Sample pack**: an empty library offers **Load sample pack** (a short circuit-basics pack
  with its notes) so the app can be tried straight away.
- Light and dark themes following the system, Material You colours on Android 12+, fixed
  green / red / amber for right, wrong and say-it. Option cards are at least 56 dp tall, the
  Next button sits at the bottom, numbers use tabular figures, feedback is announced to
  screen readers, and every option reads as "Option B: …".

- **Spaced review.** Every answer updates the question's memory model (an FSRS 4.5 port with the published
  default weights): a stability in days and a difficulty. A question is **due** when its predicted recall falls
  below 90 %, and the **Due for review** length asks the most-forgotten first, topics interleaved. Guesses come
  back sooner and sure answers later; there are no exam dates.
- **How questions are asked** (setup): answer in your head first (options hidden until shown), say how sure you
  are (Sure, Unsure, Guess), bring missed questions back later in the same quiz (tutor mode, first tries score),
  and mix topics. After a wrong answer the quiz says why that option is wrong, when the pack says so.
- **Progress** for each module: mastery levels per topic (not started, attempted, familiar, proficient, mastered,
  from the memory model), questions due, and a calibration table (how often "Sure" answers were right).
- **Focus timer**: fixed work and break blocks (25/5, 12/3, 50/10), a task and an if-then plan at the start, "did
  you finish?" and a park-it note at the end, a movement break, random attention check-ins, a bedtime cut-off,
  generated brown, pink or white noise (silence by default) and a silence-against-noise experiment. The focus
  dashboard sums the last week. On Android it can also switch on Do Not Disturb; on Windows it can keep the
  window on top.
- **Reels lock** (alarms app only): a breathing pause each time Reels open, with "Close Instagram" first and a
  count of today's attempts; looser settings only start tomorrow; each unlock asks more right answers; an optional
  cooldown; and the question format changes weekly. The lock and alarms ask due questions first, questions that
  test understanding before plain recall.

## Question pack format

A pack is one JSON file, `format: "studypack-mcq"`, `schemaVersion: 1`:

```json
{
  "format": "studypack-mcq",
  "schemaVersion": 1,
  "pack": {
    "id": "ee5105-ecg-amp",
    "title": "ECG Amplifier: Single-Supply Bench Demo",
    "moduleCode": "EE5105",
    "moduleName": "Applied Circuit Design for Medical Electronics",
    "version": "1.0.0",
    "created": "2026-11-18",
    "notes": ["EE5105-ecg-amp-overview.pdf"]
  },
  "topics": [{ "id": "cmrr", "name": "CMRR" }],
  "questions": [
    {
      "id": "cmrr-001",
      "topic": "cmrr",
      "type": "single",
      "difficulty": 2,
      "prompt": "Why does the CMRR graph peak near 5 Hz?",
      "correct": "Time-constant mismatch at low f, resistor ratio mid-band, stray C at high f",
      "distractors": ["…", "…", "…"],
      "explanation": "…",
      "modelAnswer": "…",
      "sayIt": "…",
      "variantGroup": null,
      "source": "Annotated Design Reference, derivation 5",
      "tags": ["demo-asked"],
      "level": "understand",
      "distractorWhy": ["Why the first distractor is wrong", "…", "…"]
    }
  ]
}
```

Every field and rule is in [`docs/SCOPE.md`](docs/SCOPE.md#32-question-pack-schema-schemaversion-1).
In short: question IDs must be unique and stay the same between versions (history is keyed
on them), there are exactly three distinct distractors, text is plain Unicode with optional
LaTeX formulas (no markdown or HTML), and re-importing replaces a pack only if its `version` is higher (otherwise
the app asks). Errors name the field and the question ID; over-long text, single-member
variant groups and a guessable "correct answer is always the longest" pattern are warnings.
Two optional fields help the newer features: `level` (`recall`, `understand`, `apply` or `process`: the question
gates ask understanding questions first) and `distractorWhy` (three short reasons, in distractor order, shown when
that wrong option is chosen). A malformed value is a warning and the field is ignored.

### Formulas

Any text field of a question can hold LaTeX maths:

| Write | For |
|---|---|
| `$f_c = \frac{1}{2\pi RC}$` | an inline formula, flowing with the text |
| `$$V_{out} = V_{in}\frac{R_2}{R_1 + R_2}$$` | a display formula, centred on its own line |
| `\(…\)` and `\[…\]` | the same, with LaTeX's own delimiters |
| `\$` | a literal dollar sign |

In JSON, backslashes are doubled: `"prompt": "What is $\\tau = RC$ for 10 kΩ and 100 µF?"`.
Ordinary prices stay text: an inline `$` only opens a formula when followed by a non-space,
and only closes one when preceded by a non-space and not followed by a digit, so "costs $5 or
$10" is left alone. Plain Unicode (τ, Ω, µ) keeps working as before, and packs without `$`
look exactly as they did.

Rendering uses [JLatexMath](https://github.com/noties/jlatexmath-android) (fractions, roots,
sub/superscripts, Greek, `\left|…\right|`, `\mathrm`, `\text`, matrices and so on). A formula
that cannot be parsed is shown as its LaTeX source in monospace. On import, unbalanced braces
and unclosed `$$`, `\(` or `\[` are reported as warnings naming the question; answer-length
checks measure the formula as shown, not its source.

### Diagrams

From 1.10.0 a pack can carry a `diagrams` list: small declarative drawings (a `canvas` of boxes
and arrows, or an `axes` plot of curves, points and circles) that the
study-pack-builder skill also draws into the notes PDF. The app draws them
natively, in theme colours for light and dark, with a full-screen pinch-zoom view. Labels are
plain Unicode and every diagram has an `alt` text for screen readers. Questions use them in
three ways:

| Field | Shows |
|---|---|
| `"diagram": "pz-resonator"` | the diagram under the prompt |
| `"diagramView": {"highlight": ["p1"], "mask": ["beta"], "hide": [...], "patch": {"p1": {"at": [1.1, 0]}}, "alt": "…", "title": "…"}` | a changed copy for this question, by element `id`: highlighted elements glow and the rest fade, masked labels show "?", patched fields are replaced |
| `"optionDiagrams": ["pz-a", {"diagram": "pz-a", "patch": {…}}, …]` | four diagrams as the answers, correct first; the answer texts become captions (`"optionCaptions": false` hides them) |

The answer texts stay required, so older app versions, group games and screen readers still
have a text version. Diagram problems are warnings, never errors: a diagram that cannot be drawn
is left out and its question is asked as text. Group games skip questions with diagrams.

**Notes PDFs** attach to a module automatically when a pack lists the file name in
`pack.notes`, or when the file name starts with a module code
(`<MODULECODE>-<topic>-overview.pdf`). Otherwise the app asks which module they are for.

## Quiz alarms

An alarm that keeps ringing until you've answered questions from your packs: wake up and revise in one go. Open the
⏰ button in the library.

> Quiz alarms are only on the `sideload-alarms` branch, built as a separate app: **StudyPack (alarms)**
> (`io.github.fianna76.studypack.alarms`, red icon), installed beside the main StudyPack. Guarding other apps' alarms
> needs notification access, which makes Play Protect block browser installs; see
> [`downloads/README.md`](downloads/README.md) for installing.

**StudyPack's own alarms.** **Add alarm** → set the time, the days it repeats (none = once) and a label. Then choose:

- **how many right answers turn it off** (1–50);
- optionally, **a number of wrong answers that also turns it off**, as a way out on a bad morning. Whichever comes
  first stops the alarm. Without it, wrong answers just show the right one and move on to another question;
- **which packs the questions come from**: all of them, whole modules, or single packs (any mix across modules).

and **the sound**: one of the phone's alarm sounds or any audio file on the phone (the phone's default alarm sound if
you pick nothing).

The alarms go into Android's own alarm schedule (the same call the Clock app uses): they ring on time in Doze and
after a restart, show the alarm icon in the status bar and are the phone's "next alarm". StudyPack can also be
picked as the app that sets alarms, so "set an alarm for 7" from a voice assistant (or another app's alarm shortcut)
makes a quiz alarm with the rules you used last.

**The phone's own alarms.** Switch on **Guard other alarm apps** to keep the alarms you already have in the Clock
app (or any other alarm app). When one goes off, StudyPack opens its questions and the Clock alarm **keeps its own
sound**, Spotify alarms included: StudyPack stays quiet while it rings. Turning the Clock alarm off, snoozing it or
letting it time out doesn't help: StudyPack then rings with its own sound (pick it under **Questions to turn it off**)
until the questions are done, and turns the Clock alarm off when they are. Switch off **Keep the other app's alarm
sound** to have StudyPack turn the Clock alarm off straight away and play its own sound instead. (StudyPack can't
play a Spotify song itself: streamed songs aren't files other apps can play.) Android has no API to
take over another app's alarm, so this works two ways:

- **by time:** Android tells apps when the phone's next alarm is due, so StudyPack rings 10 seconds after it. This
  needs no special access (it can't see past one of StudyPack's own alarms that comes first);
- **by notification:** watching for the alarm app's full-screen "alarm" notification, which needs **notification
  access**. This is what keeps the Clock alarm's sound, notices it being snoozed or turned off, and turns it off at
  the end. If Android greys the switch out as a *restricted setting* (it does for APKs installed from a browser or
  file manager): App info → ⋮ → **Allow restricted settings**, then switch it on. Timers are left alone.

Allow **Display over other apps** too: while the Clock alarm's screen is on, Android won't let StudyPack's questions
take over the screen without it (they wait behind StudyPack's alarm notification instead).

**While it rings:**

- the questions open over the lock screen (no need to unlock), one at a time, each with its explanation after you
  answer; answers count towards the question's history like a tutor-mode quiz, so misses become weak spots;
- touching the screen quietens the alarm for 30 seconds so you can read; it comes back if you stop;
- Back does nothing, the notification has no dismiss button, swiping it away brings it back, and the alarm volume
  is kept from being turned right down. Restarting the phone doesn't stop it either: it rings again after the
  restart (if it started less than 12 hours ago), with your answers so far;
- if the alarm's packs have been deleted it uses every pack, and with no questions in the library at all it can be
  turned off without any.

**Try it now** rings at once with the guard's rules, to see what it's like (it turns off the same way).

**Instagram Reels lock** (alarms app, from 1.13.0). At the bottom of the alarms screen, switch on **Lock Reels after a
time limit** and set:

- **Free Reels each day**: minutes of Reels before they first lock (starts again at midnight; 0 asks straight away);
- **Each unlock gives**: minutes of Reels each round of questions unlocks;
- the questions: how many right answers unlock Reels (optionally also after a number of wrong ones) and which packs.

Only time actually spent in Reels counts: the Reels tab, or a reel opened full screen from the feed, Explore, a
profile or a message. The feed, stories and messages are never locked. Once the time is used up, the questions cover
Reels each time they're opened; **Leave Reels** (or Back) backs out to the rest of Instagram instead. It needs
**StudyPack Reels lock** switched on under Settings → Accessibility (for an APK install, App info → ⋮ → **Allow
restricted settings** first). It tells Reels apart by Instagram's own view names, which an Instagram update could
change; **Guard log** on the card shows when it saw Reels open and close.

Android must allow a few things for alarms to ring; the alarms screen says if one is missing and opens the right
setting: notifications, full-screen notifications (Android 14+), Alarms & reminders (Android 12), and preferably no
battery optimisation (some phones otherwise delay apps in the background).

> Like any alarm app, StudyPack can't stop someone force-stopping it from Settings or uninstalling it.

## Drive sync

StudyPack can keep itself in step with one Google Drive folder, with no taps. It never talks to
Google directly. It talks to a small Apps Script web app (the *relay*) running under the
folder owner's Google account, so the app needs no Google sign-in.

**Set up:** ⋮ → **Drive sync** in the library. Paste the relay URL (it ends in `/exec`) and your
token, check the device name, switch on **Sync automatically** and tap **Save**. **Test
connection** should then say *Connected to StudyPack Sync*. The URL and token stay on the
phone. They are left out of Android's cloud backup.

**What happens:**

- **Packs appear by themselves.** Put a `.studypack.json` and its overview PDF in the folder's
  `packs/`. They are imported at the next sync, through the same checks as **Import**. A newer
  `pack.version` updates the pack and keeps history for unchanged question IDs. The same or an
  older version changes nothing. A file that fails the checks is listed under *Files not
  imported* and doesn't hold up the others. A PDF that no pack lists (and whose name doesn't
  start with a module code) waits until a pack that lists it arrives.
- **Progress is saved** to `devices/<device name>/progress.json`, but only when it changed. The
  file holds the answer history per pack and question ID, quiz scores and reading positions.
- **Removing a file from Drive never removes it from the app.** Deleting stays a manual action.
  A pack you delete in the app comes back only if its file in Drive changes.
- **When:** every hour (only on Wi-Fi unless you switch that off), when the app opens (at most
  every 5 minutes), when a quiz finishes, and on **Sync now**. Network problems are retried
  with backoff. A rejected token stops and says so on the Drive sync screen.

The relay's API, and why it is a relay rather than the Drive API, are in
[`docs/DRIVE_SYNC.md`](docs/DRIVE_SYNC.md).

## Install the APK

1. Copy `StudyPack-1.10.0-release.apk` to your phone (Android 8.0 or newer). The APK comes
   from a [CI run's](../../actions) artifacts or from a local build (below).
2. Open it and allow installs from that source when prompted.
3. Tap **Load sample pack** to try it, or **Import** to pick your own packs and notes.

> Builds made without your own signing key are signed with a debug key. They are fine for
> sideloading, but an update signed with a different key must be installed fresh (uninstall
> first). See *Release signing* below.

## Build from source

Requirements: JDK 17+ (JDK 21 recommended) and the Android SDK with platform 37
(`ANDROID_HOME` or `local.properties`). The Gradle wrapper downloads everything else.

```bash
./gradlew assembleRelease   # → app/build/outputs/apk/release/StudyPack-1.10.0-release.apk
./gradlew assembleDebug     # → debug build (installs alongside release as "…studypack.debug")
./gradlew lint test         # static analysis + all unit, Robolectric and Compose UI tests
```

`ScreenRenderTest` renders every screen in light and dark themes and writes PNGs to
`app/build/outputs/screenshots/`.

### Release signing

Create `keystore.properties` in the project root (it is git-ignored):

```properties
storeFile=/absolute/path/to/release.jks
storePassword=…
keyAlias=…
keyPassword=…
```

Or set the environment variables `STUDYPACK_KEYSTORE_FILE`, `STUDYPACK_KEYSTORE_PASSWORD`,
`STUDYPACK_KEY_ALIAS` and `STUDYPACK_KEY_PASSWORD`. Without either, release builds fall back to
the debug key.

CI signs with the repository secrets `STUDYPACK_KEYSTORE_BASE64` (the keystore, base64-encoded),
`STUDYPACK_KEYSTORE_PASSWORD`, `STUDYPACK_KEY_ALIAS` and `STUDYPACK_KEY_PASSWORD` (Settings →
Secrets and variables → Actions). Published APKs from 1.8.2 on are signed with the StudyPack
release key (certificate SHA-256 `C1:E8:DE:E3:…:BA:DE:13:99`); keep the keystore somewhere
private and backed up, because an APK signed with any other key can't update the app.

## Project structure

```
app/          Android app: Compose UI, ViewModels, Room/DataStore data layer, import pipeline,
              PDF viewer (PdfRenderer) and notes text extraction for speed reading (PdfBox-Android),
              quiz alarms (alarm/: AlarmManager scheduling, ringing service, Clock-app guard)
core/quiz/    Pure Kotlin: the .studypack.json format, its validator, session building
              (stratified picks, variant groups, weak spots, option shuffling) and scoring
core/rsvp/    Pure Kotlin: tokenizer, optimal recognition point, pacing, playback engine
desktop/      StudyPack for Windows, macOS and Linux (Tauri + Preact); see desktop/README.md
docs/         The scope plan, Drive sync and screenshots
```

| | |
|---|---|
| Language | Kotlin 2.4, coroutines and Flow, kotlinx.serialization |
| UI | Jetpack Compose, Material 3, Navigation 3 |
| Data | Room (exported schemas), DataStore, app-private file storage |
| Sync | WorkManager, OkHttp (Drive sync through an Apps Script relay) |
| Maths | JLatexMath for Android (native LaTeX rendering, offline) |
| Build | Gradle 9.8, AGP 9.4, version catalog, R8 |
| SDK | min 26 (Android 8.0), target/compile 37 |
| Tests | JUnit 4, coroutines-test, Robolectric, Compose UI test, WorkManager testing, MockWebServer |

The quiz engine and validator are tested against the real 183-question EE5105 ECG pack,
including 1,000-seed property loops (every topic covered, one instance per variant group,
correct answer tracked through the shuffle, seeded sessions reproducible).

## Continuous integration

`.github/workflows/android.yml` runs lint, all tests and `assembleRelease` on every pull
request and push to `main`, and uploads the APK, the screens drawn by `ScreenRenderTest` and the
Room schemas as build artifacts.

## History

This repository began as SpeedRead, an RSVP reader for EPUBs, PDFs and news. StudyPack keeps
its RSVP engine (`core/rsvp`) as a secondary tool and drops the rest (news, sports, EPUB,
widgets, notifications), so the app works offline. Its only network permission is internet access, used
by the optional Drive sync (from 1.5.0) and online group games. Quiz alarms (1.9.0) add the alarm, notification and
foreground-service permissions listed in [PRIVACY.md](PRIVACY.md).
