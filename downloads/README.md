# StudyPack (alarms): sideload-only

This is the **sideload-alarms** branch: Android 1.13.0, **StudyPack (alarms)**, which is StudyPack plus **quiz alarms**.
It's a separate app with a red icon, installed beside the everyday StudyPack (on the
[main downloads page](https://github.com/Fianna76/studypack/tree/main/downloads)) rather than over it. The two keep
their own packs, history and settings: import your packs into this one too, or set up **⋮ → Drive sync** in it.

**Quiz alarms** only turn off once you've answered enough questions from your packs.
- Set StudyPack's own alarms, or guard the alarms you already have in the Clock app. Those keep their own sound,
  Spotify songs included, while the questions show.
- Choose how many right answers turn it off, and optionally how many wrong ones also do. Questions can come from
  all your packs, whole modules or single packs.
- Each alarm can use one of the phone's alarm sounds or any audio file.

**New in 1.13.0**: **Instagram Reels lock**. After a free daily allowance of Reels (you choose how many minutes),
Reels lock behind questions from your packs; answering them unlocks another stretch of Reels (also your choice). Only
the Reels section is locked: the feed, stories and messages stay open. Set it up at the bottom of the alarms screen
and switch on **StudyPack Reels lock** under Settings → Accessibility.

**New in 1.12.0**: **pictures in diagrams**. A pack can embed pictures (such as card art) in its diagrams, so a quiz
can ask "which card is this?" or show four pictures as the answers. Pictures are stored inside the pack, never fetched.

**New in 1.11.6**: **explanations when Memorise is paused**. Pause a run and the card shows the answer with a longer
explanation of the item (for packs that include one, such as EE445 and EE4101 Past Papers). Paused on a prompt,
**Show the answer and explanation** reveals it. A pack synced before you updated gets its explanations on the next sync.

**New in 1.11.5**: **Not answered yet** in quiz setup, a quiz of only the questions you haven't answered or skipped
yet. Acronyms are now only asked as "What does X stand for?", and the wrong answers keep the same initials (e.g. TCP:
Transfer Control Protocol), so the letters no longer give the answer away.

**New in 1.11.4**: **change Memorise settings mid-run**. The settings button at the top of a run opens its setup
without ending it: change what to memorise, the timings, cycling or shuffle, then **Carry on** from the same item (or
**Start over**). Back also returns to the run, paused, with the changes made.

**New in 1.11.1 to 1.11.3**: a ringing alarm now opens its questions over the lock screen by itself, so you can
turn it off without unlocking the phone (1.11.0 only showed a notification there). When a guarded Clock alarm goes
off with the screen off, its own alarm screen no longer hides the questions: they're brought back in front. Samsung's Clock alarms are now recognised with the
screen off too, and **Guard log** on the alarms screen shows what StudyPack saw if a guarded alarm still doesn't ring.

**New in 1.11.0**, the same as the main app: **Memorise**, a flash-card helper for acronyms, definitions,
formulas, parts of formulas, diagrams and their labelled parts, and lists whose order matters. Each item shows its
cue, then the answer, then pauses, and repeats as many times as you set (each item in turn, or the whole set
cycling), followed by an optional quiz on just those items. Quiz setup also lets you switch memorisation,
calculation or diagram questions off.

**Also in 1.10.0**, the same as the main app: **diagrams in quizzes** (with the question, as answers,
highlighted or masked), **clickable contents pages** in the notes, **joining a game inside the app** (and **Leave**
to join the next one), **lobbies that last** (the host picks **Play another quiz** and everyone stays in), **topic
filters that are kept**, and **a slider for quiz length**.

## Why it's separate, and how to install it

Guarding the Clock app's alarms needs **notification access**. Google Play Protect blocks any app downloaded in a
browser that asks for it ("App blocked to protect your device") and offers no "Install anyway". Two ways past it:

1. **Pause Play Protect for one install.** Play Store → your profile picture → **Play Protect** → ⚙ → switch off
   **Scan apps with Play Protect**. Install the APK below, then switch scanning back on.
2. **Install from a computer with adb**, with USB debugging on:

   ```bash
   adb install -r StudyPack-Android.apk
   ```

Then, to guard the Clock app's alarms, from StudyPack's alarms screen:
- allow **notification access** (first App info → ⋮ → **Allow restricted settings**). StudyPack then sees the Clock
  alarm ring, keeps its sound playing while you answer, and turns it off when you're done;
- allow **Display over other apps**, so the questions open by themselves over the Clock alarm's screen (otherwise
  tap StudyPack's alarm notification).

Even without notification access, StudyPack rings 10 seconds after the phone's next alarm from another app.

| Device | Download |
|---|---|
| **Android phone** | [StudyPack-Android.apk](https://github.com/Fianna76/studypack/raw/sideload-alarms/downloads/StudyPack-Android.apk) (StudyPack (alarms) 1.11.3). Installs beside the main StudyPack. Had 1.9.2 from this page? That was the old, combined build: uninstall it once you've moved to this one. |
| **Windows 10/11** | [StudyPack-Windows-setup.exe](https://github.com/Fianna76/studypack/raw/sideload-alarms/downloads/StudyPack-Windows-setup.exe) (desktop 1.6.0, the same as on main; no alarms on desktop). If "Windows protected your PC" appears: **More info → Run anyway**. ([.msi version](https://github.com/Fianna76/studypack/raw/sideload-alarms/downloads/StudyPack-Windows.msi)) |
| **Mac** | [StudyPack-macOS.dmg](https://github.com/Fianna76/studypack/raw/sideload-alarms/downloads/StudyPack-macOS.dmg). The first time, right-click the app → **Open** → **Open**. |
| **Linux (Ubuntu/Debian)** | [StudyPack-Linux.deb](https://github.com/Fianna76/studypack/raw/sideload-alarms/downloads/StudyPack-Linux.deb). Install with `sudo apt install ./StudyPack-Linux.deb`. |
