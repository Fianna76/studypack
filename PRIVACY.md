# StudyPack privacy policy

_Last updated: 8 December 2026 (StudyPack (alarms) 1.10.0, the sideload-only alarms build)_

StudyPack is built to work without collecting anything about you.

## What StudyPack collects

Nothing. StudyPack has no accounts, no advertising, no analytics and no crash reporting.

## Drive sync (optional, off by default)

From version 1.5.0 StudyPack has the internet permission, used only for Drive sync. Sync is off
until you enter a relay URL and token and switch it on. When it is on, the app talks only to
that URL: a Google Apps Script web app run by whoever owns the Drive folder. It downloads
question packs and notes PDFs from the folder's `packs/`. It uploads one file,
`devices/<device name>/progress.json`, containing your answer history per question, quiz
scores and reading positions in notes. Nothing goes to the developer or to anyone else, and
nothing is sent while sync is off. The relay URL and token are kept on your device and left out
of cloud backups.

Android also lists a few permissions that come with WorkManager, the system library that runs
the sync in the background: network state (to wait for Wi-Fi), wake lock (to finish a sync),
and run at startup (to keep the hourly schedule after a restart). They do nothing while sync is
off.

## Play together (group games)

While you host a group game, StudyPack runs a small web server on your local network (port 8765), so other people's
browsers on the same Wi-Fi or hotspot can join. It serves the game page and receives each player's chosen name and
answers. It stops when you leave the game screen. Nothing goes over the internet. Anyone on the same network who
opens the address can join while the game runs. When you join someone else's game, your browser sends the name you
type and your answers to their device.

**Online rooms:** if an online relay is set up (for eduroam and other networks), the game also goes through it:
- the host's app sends the game's state (questions, player names, answers and scores) to the relay;
- players' browsers send their names and answers to the relay;
- the relay passes these on in memory and stores only the room's host secret, forgotten a day after the room was last
  used.

The relay runs on the Cloudflare account of whoever deployed it (see relay/README.md), and Cloudflare's request logs
apply. Without a relay, nothing goes over the internet.

## Quiz alarms

Quiz alarms are set, ring and are answered entirely on your device; nothing about them goes over the internet. They
need a few permissions, each only used for alarms:

- **Alarms & reminders** (exact alarms), so an alarm rings on time, also after a restart (**run at startup**);
- **notifications** and **full-screen notifications**, so a ringing alarm can show its questions over the lock screen;
- **display over other apps** (optional; you switch it on), so a ringing alarm can open its questions while another
  app's screen is showing, such as the Clock alarm's;
- **foreground service (media playback)**, **wake lock** and **vibrate**, to keep ringing at alarm volume until the
  questions are answered. While an alarm rings, StudyPack also keeps the alarm volume from being turned right down.

**Guarding other alarm apps** (optional, off by default) reads the time of the phone's next alarm and which app set
it, which Android shows any app (it's also on the alarms screen), so StudyPack can ring just after it. It also needs
**notification access**, which you switch on
yourself in Android's settings. With it, Android shows StudyPack every notification, but StudyPack only looks at
notifications of a ringing alarm (category "alarm" with a full-screen screen) and ignores the rest. It reads the
alarm's title (shown on the questions screen), notices when that alarm stops or is snoozed (so StudyPack's own sound
takes over), and presses the alarm's own Dismiss button to turn it off once the questions are done (or straight away,
if you chose not to keep its sound). Nothing from any notification is stored or sent. You can turn notification access off at any time
in Android's settings.

If you pick an audio file as an alarm sound, StudyPack keeps permission to read that one file so it can play it when
the alarm rings; it is only played, never copied or sent.

## Instagram Reels lock

The Reels lock (optional, off by default) is an **accessibility service** that you switch on yourself under Settings >
Accessibility ("StudyPack Reels lock"). Android only sends it Instagram's screens. From them it reads which of
Instagram's views are on screen, by their names (such as the Reels tab and the Reels viewer), to tell whether Reels are
open; it never reads text, pictures, videos, messages or anything you type. It uses the Back button for you only when
you choose **Leave Reels**. All it keeps is today's Reels time and the questions in progress, in the app's settings;
nothing is sent anywhere. You can turn it off at any time, in the app or in Android's settings.

Alarms, their settings and the alarm ringing at the moment are kept in the app's settings, which Android's cloud
backup includes.

## What stays on your device

The question packs and notes PDFs you import, your answer history, quiz results and
settings are stored in the app's private storage on your device. Uninstalling the app
deletes them (the copy of your progress in the Drive folder, if you use sync, stays there).

Files are only read when you pick them with the system file picker or send them to
StudyPack with "Open with" or "Share". The app asks for no storage permission.

## Backups

Android's cloud backup only includes StudyPack's settings, apart from the Drive sync URL and
token. A device-to-device transfer (for
example when setting up a new phone) moves everything, as with any app.

## Contact

Questions about this policy can be raised as an issue on the project's repository.
