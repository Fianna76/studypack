# StudyPack desktop

StudyPack for Windows, macOS and Linux: the Android app's quizzes, notes viewer and speed reader in a small native app.
It is built with [Tauri](https://tauri.app), so it uses the webview the system already has (WebView2 on Windows, WebKit
on macOS and Linux) instead of shipping a browser. Installers are a few MB, and the app starts quickly and needs little
memory.

## Features

The same as the Android app (see the main README), adapted for a keyboard and a big screen:

- **Import:**
  - the **Import** button (press **I**), several files at once;
  - drag packs and PDFs onto the window;
  - **Load sample pack** in an empty library.
- **Same import rules as Android:**
  - files are checked by their content, not their name;
  - packs are imported before PDFs, so notes named in `pack.notes` attach to that pack's module;
  - every pack is validated;
  - an equal or older version asks before replacing, except the same version with diagrams over a copy without them;
  - history is kept for question IDs that didn't change.
- **Library by module:** notes and packs side by side, with last and best scores and how many questions are marked for
  revision. You can delete a pack, a notes PDF or a whole module.
- **Quizzes:**
  - a length slider (1 to every question the topics leave), My weak spots and Marked for revision;
  - topic chips and Demo-asked only, with **Deselect all** and **Clear filters**; the filters and the slider are
    kept per pack or module, whether or not the quiz starts;
  - tutor mode or exam conditions;
  - **diagrams** under a question or as its four answers, with parts highlighted, hidden or masked ("?"), drawn as SVG in
    theme colours; click one to open it larger and zoom (buttons, **+**/**−** or Ctrl+wheel). Group games skip
    diagram questions;
  - calculation variants;
  - **Don't know** (skip and mark for revision);
  - results by topic, with Retry missed and Retry skipped.
- **Quiz keyboard shortcuts:** **1–4** or **A–D** to answer, **Enter** for next, **?** for Don't know, **Esc** to end.
- **LaTeX** in questions, answers, explanations and say-it lines, drawn with KaTeX as MathML. It's offline, needs no
  fonts, and follows the theme.
- **Notes viewer:** pages drawn by pdf.js as you scroll, zoom (**+**/**−**/**0**), go to page (**G**), and the page you
  were on is remembered.
  - **Ctrl+F** (**⌘F**, or **/**) searches the notes' text, ignoring case and accents: matches are highlighted,
    **Enter**/**Shift+Enter** (or **F3**, **Ctrl+G**) go to the next or previous one, **Esc** closes the search;
  - the contents page is clickable: an entry scrolls to its section's heading (the PDF's own links work too).
- **Speed reading** from the start or from the viewer's page (**S**). It uses the same section detection as Android:
  - reading starts at section 1 and skips the title page, contents and sources;
  - a sections list (**L**);
  - **Space** to play, **←/→** for sentences, **[ ]** for sections, **↑/↓** for ±25 wpm (100–1,000);
  - **T** shows the section as text, and clicking a word continues from it;
  - the exact word is remembered.
- **Play together** (group game): **Play together** on the quiz setup screen hosts a Kahoot-style game. Players on the
  same network join by QR code or address in any browser and vote. With the [relay](../relay/README.md), players on
  eduroam or any other network join an online room by its code. The first to join is the host and can run the game
  from their phone (and hand that on), each step moves on by itself after 30 s, and everyone can review every question
  at the end. **Play another quiz** (or **Change quiz** in the lobby, **Queue next quiz** mid-game) opens the next
  quiz's lobby with everyone still in. **Join a game** plays someone else's game in the app; **Leave** takes you out. The reveal shows the votes and the group's choice,
  followed by points, a leaderboard and a podium. Show this window on a projector. See
  [`../docs/GROUP_GAME.md`](../docs/GROUP_GAME.md). Windows asks once whether StudyPack may accept connections: allow it
  on private networks.
- **Drive sync** (optional, the same relay and folder as the Android app): packs and PDFs put in the folder's `packs/`
  appear by themselves, and progress goes to `devices/<computer name>/progress.json`. It runs when the app opens, every
  hour while it's open, after each quiz, and on **Sync now**. The URL and token stay on the computer. See
  [`../docs/DRIVE_SYNC.md`](../docs/DRIVE_SYNC.md).
- **Light and dark themes**, following the system.

Everything is stored in the app's own data folder (the webview's IndexedDB): packs, notes PDFs, history, scores and
settings. Nothing is sent anywhere except to the Drive sync relay, and only once you set it up.

## Install

Installers come from the **Desktop** workflow's build artifacts (Actions → Desktop → the latest run →
*StudyPack-desktop-Windows / macOS / Linux*):

| | File | Notes |
|---|---|---|
| Windows 10/11 | `StudyPack_1.4.0_x64-setup.exe` (or the `.msi`) | Installs for the current user, no admin needed. The build is unsigned, so SmartScreen may say "Windows protected your PC": choose **More info → Run anyway**. WebView2 is built into Windows 10/11. |
| macOS 11+ | `StudyPack_1.4.0_universal.dmg` | Apple silicon and Intel. Unsigned: the first time, right-click the app → **Open** → **Open**. If macOS says the app "is damaged", run `xattr -dr com.apple.quarantine /Applications/StudyPack.app` once. |
| Linux | `.deb` (Debian, Ubuntu) or `.AppImage` | `sudo apt install ./StudyPack_1.4.0_amd64.deb`, or `chmod +x` the AppImage and run it. Needs WebKitGTK 4.1, which the .deb pulls in. |

## Build

You need Node 22 and Rust (stable). On Linux you also need the WebKitGTK headers:

```bash
sudo apt install libwebkit2gtk-4.1-dev librsvg2-dev libayatana-appindicator3-dev
```

```bash
npm ci
npm test               # engine, storage, import, PDF and sync unit tests (plain node)
npm run typecheck
npm run tauri dev      # the app with live reload
npm run tauri build    # installers in src-tauri/target/release/bundle/
```

`npm run build` builds only the web app into `dist/`. It also runs in a browser: serve `dist/` and open it.
`node tests/e2e.mjs` drives that build in Chromium through import, a quiz with Don't know, results, the notes viewer
and the speed reader. It needs Playwright and a Chromium.

## How it is put together

```
src/engine/   Pure TypeScript, shared logic with no DOM: the pack format and validator, sessions and scoring, LaTeX
              (study.ts, shared with studyreels), diagrams (diagram.ts: reading, question views, layout and SVG, a
              port of core/quiz Diagram.kt and DiagramScene.kt), speed reading (rsvp.ts, a port of core/rsvp) and notes sections
              (notes.ts, a port of NotesStructure). node runs these files directly for the tests.
src/data/     IndexedDB storage (db.ts), the import pipeline (importer.ts), pdf.js (pdf.ts, loaded on first use) and
              Drive sync (sync.ts).
src/ui/       Preact screens: library, module, setup, quiz and results, notes viewer, speed reader, Drive sync.
src/game/     The group game: its logic (engine.ts, shared rules with the Android app) and the host session (host.ts).
src-tauri/    The Rust shell: one window, plus commands: relay_post (Drive sync without CORS), device_name, and the
              group game's local network server (game.rs: game_start, game_broadcast, game_stop) and open_url.
../game/web/  The group game's player page, served to players' browsers (shared with the Android app).
```

| | |
|---|---|
| Shell | Tauri 2 (Rust), the system webview |
| UI | Preact, TypeScript, plain CSS |
| PDFs | pdf.js (legacy build, for older WebKit) |
| Maths | KaTeX (MathML output) |
| Build | esbuild |
| Tests | node (unit, with fake-indexeddb and the real pdf.js), Playwright (browser) |

The app is about 0.4 MB of script plus pdf.js (0.4 MB, loaded the first time a PDF is opened or imported) and its
worker (1 MB).
