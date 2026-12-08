# StudyPack with quiz alarms (sideload-only)

This is the **sideload-alarms** branch: Android 1.9.2, which is StudyPack plus **quiz alarms**. The everyday app,
without alarms, is on the [main downloads page](https://github.com/Fianna76/studypack/tree/main/downloads).

**Quiz alarms** only turn off once you've answered enough questions from your packs.
- Set StudyPack's own alarms, or guard the alarms you already have in the Clock app. Those keep their own sound,
  Spotify songs included, while the questions show.
- Choose how many right answers turn it off, and optionally how many wrong ones also do. Questions can come from
  all your packs, whole modules or single packs.
- Each alarm can use one of the phone's alarm sounds or any audio file.

## Why it's separate, and how to install it

Guarding the Clock app's alarms needs **notification access**. Google Play Protect blocks any app downloaded in a
browser that asks for it ("App blocked to protect your device") and offers no "Install anyway". Two ways past it:

1. **Pause Play Protect for one install.** Play Store → your profile picture → **Play Protect** → ⚙ → switch off
   **Scan apps with Play Protect**. Install the APK below, then switch scanning back on.
2. **Install from a computer with adb**, with USB debugging on:

   ```bash
   adb install -r StudyPack-Android.apk
   ```

Then, to guard the Clock app's alarms: App info → ⋮ → **Allow restricted settings**, and allow notification
access from StudyPack's alarms screen.

| Device | Download |
|---|---|
| **Android phone** | [StudyPack-Android.apk](https://github.com/Fianna76/studypack/raw/sideload-alarms/downloads/StudyPack-Android.apk) (1.9.2, with quiz alarms). It installs over the main StudyPack 1.8.2 and keeps your data. Coming from 1.8.1 or earlier? Uninstall that first: it was signed with an older key. |

**Going back to the main app** installs as an update only once main's version code is higher than this one's
(1.8.2 is lower, so for now that means uninstalling, which deletes your history). For maintainers: keep this branch
ahead by bringing main's changes in with `git merge origin/main` and then raising `appVersionCode` above main's
in `app/build.gradle.kts`.
