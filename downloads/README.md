# StudyPack downloads

Android 1.12.0 and desktop 1.7.0 for Windows (the Mac and Linux files here are still desktop 1.6.2). New in this version:
- **Pictures in diagrams**: a pack can embed pictures (such as card art) in its diagrams, so a quiz can ask
  "which card is this?" or show four pictures as the answers. Pictures are stored inside the pack, never fetched
  from the web; a masked picture shows a "?" panel.

New in Android 1.11.2 and desktop 1.6.2:
- **Explanations when Memorise is paused**: pause a run and the card shows the answer with a longer explanation of
  the item (for packs that include one, such as EE445 and EE4101 Past Papers). Paused on a prompt, **Show the answer
  and explanation** reveals it without giving the answer away while the run plays. A pack synced before you updated
  gets its explanations on the next sync.

New in Android 1.11.1 and desktop 1.6.1:
- **Change Memorise settings mid-run**: the settings button at the top of a run opens its setup without ending it.
  Change what to memorise, the timings, cycling or shuffle, then **Carry on** from the same item (or **Start over**).
  Back also returns to the run, paused, with the changes made. Your choices are kept when you leave and come back.
- **Hold a group quiz for discussion** (desktop host, and the host's phone): after a question is answered, **Hold for
  discussion** (or **H**) keeps the answer up until you move on, instead of it moving on by itself after 30 s.
  **Let it run on** starts the countdown again.
- **Not answered yet**: a quiz of only the questions you haven't answered or skipped yet (Android and desktop).
- **Fairer acronym questions**: acronyms are only asked as "What does X stand for?", and the wrong answers keep the
  same initials (e.g. TCP: Transfer Control Protocol), so the letters no longer give the answer away.

New in 1.11.0 and 1.6.0:
- **Memorise**: a flash-card helper for what must be learned word-perfect (acronyms, definitions, formulas, parts of
  formulas, diagrams and their labelled parts, and lists whose order matters). Each item shows its cue, then the
  answer, then pauses, and repeats as many times as you set. You choose the timings, and whether each item repeats
  before the next (A A A, B B B) or the whole set cycles (A B C, A B C). Open it with **Memorise** on a module.
- **A quiz after Memorise**, testing only what you just memorised, with wrong answers drawn from the other items.
- **Kinds of question** in quiz setup: switch memorisation, calculation or diagram questions off (or back on).
- The sample pack has 14 items to memorise.

Also new since 1.8.2 on Android: **diagrams in quizzes** (with the question, as answers, highlighted or masked),
clickable contents pages in the notes, joining a game inside the app, lobbies that last between quizzes, topic
filters that are kept, and a slider for quiz length.

Still there: **Play together** with online rooms (players on eduroam, other Wi-Fi or mobile data join by a 5-letter
room code), a player hosting the game from their phone, questions moving on by themselves after 30 s, and a
review of every question at the end.

> **Updating from 1.8.1 or earlier on Android: uninstall first, once.** From 1.8.2, StudyPack is signed with a
> new, permanent key. The key used for earlier versions was lost, so Android won't install 1.8.2 over them
> ("App not installed"). Uninstalling deletes your answer history, reading positions and settings. Packs come back
> with **⋮ → Drive sync** if you use it; otherwise re-import them. Later updates install over 1.8.2 as normal and keep
> your data.

Open the link for your device in its browser and the installer itself downloads. There's no zip, and you don't need
to sign in. These links stay the same when new versions come.

| Device | Download |
|---|---|
| **Android phone** | [StudyPack-Android.apk](https://github.com/Fianna76/studypack/raw/main/downloads/StudyPack-Android.apk). Open it after downloading. Coming from 1.8.1 or earlier? Uninstall that first (see above). |
| **Windows 10/11** | [StudyPack-Windows-setup.exe](https://github.com/Fianna76/studypack/raw/main/downloads/StudyPack-Windows-setup.exe). If "Windows protected your PC" appears: **More info → Run anyway**. ([.msi version](https://github.com/Fianna76/studypack/raw/main/downloads/StudyPack-Windows.msi)) |
| **Mac** | [StudyPack-macOS.dmg](https://github.com/Fianna76/studypack/raw/main/downloads/StudyPack-macOS.dmg). The first time, right-click the app → **Open** → **Open**. |
| **Linux (Ubuntu/Debian)** | [StudyPack-Linux.deb](https://github.com/Fianna76/studypack/raw/main/downloads/StudyPack-Linux.deb). Install with `sudo apt install ./StudyPack-Linux.deb`. |

How to play together: [docs/GROUP_GAME.md](../docs/GROUP_GAME.md).
