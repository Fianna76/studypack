# StudyPack (alarms): sideload-only

This is the **sideload-alarms** branch: Android 1.10.0, **StudyPack (alarms)**, which is StudyPack plus **quiz alarms**.
It's a separate app with a red icon, installed beside the everyday StudyPack (on the
[main downloads page](https://github.com/Fianna76/studypack/tree/main/downloads)) rather than over it. The two keep
their own packs, history and settings: import your packs into this one too, or set up **⋮ → Drive sync** in it.

**Quiz alarms** only turn off once you've answered enough questions from your packs.
- Set StudyPack's own alarms, or guard the alarms you already have in the Clock app. Those keep their own sound,
  Spotify songs included, while the questions show.
- Choose how many right answers turn it off, and optionally how many wrong ones also do. Questions can come from
  all your packs, whole modules or single packs.
- Each alarm can use one of the phone's alarm sounds or any audio file.

**Also new in 1.10.0**, the same as the main app: **diagrams in quizzes** (with the question, as answers,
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
| **Android phone** | [StudyPack-Android.apk](https://github.com/Fianna76/studypack/raw/sideload-alarms/downloads/StudyPack-Android.apk) (StudyPack (alarms) 1.10.0). Installs beside the main StudyPack. Had 1.9.2 from this page? That was the old, combined build: uninstall it once you've moved to this one. |
