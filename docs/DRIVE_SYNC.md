# Drive sync

StudyPack keeps itself in step with one Google Drive folder (`StudyPack Sync`), with no taps:

- **Pull (Drive → app):** `.studypack.json` packs and notes PDFs in `packs/` are downloaded and
  imported.
- **Push (app → Drive):** progress goes to `devices/<device name>/progress.json` whenever it
  changes.

The desktop app (`desktop/`) syncs with the same folder in the same way: same relay, same rules, same progress
file, under its own device name. It calls the relay from Rust, so CORS doesn't apply. Its code is in
`desktop/src/data/sync.ts`.

The app never calls the Drive API. It calls an **Apps Script web app**, the relay, which runs
under the folder owner's account and reads and writes the folder for it. The relay code is kept
with the folder owner, not in this repository, and so are its URL and tokens. Users type the
URL and token into **⋮ → Drive sync**.

## Relay API (what the app relies on)

There is one endpoint, the `/exec` URL. Every call is a `POST` of JSON with the token in the
body, never in the URL. Google answers with a `302` to `script.googleusercontent.com`, which
OkHttp follows as a `GET`. Every answer is JSON with `ok: true|false`, and `error` when it's
false. A non-JSON answer means a wrong URL, a `/dev` URL, or a deployment not shared with
*Anyone*.

| action | request | answer |
|---|---|---|
| `ping` | – | `root` (folder name), `now` |
| `list` | `path` (relative, not recursive) | `files: [{id, name, mimeType, size, modified}]`, or `[]` if the path doesn't exist |
| `get` | `id` | `dataB64` (standard base64), `name`, `mimeType`, `modified`; `too_large` over 25 MB, `outside_sync_folder` |
| `put` | `path` (must be under `devices/`), `name`, `mimeType`, `dataB64` | `id`, `modified`; text and JSON are overwritten in place (Drive keeps revisions) |

How the app treats each error:

| `error` | App |
|---|---|
| `unauthorised` | Stops (`Result.failure()`), shows "Token rejected." |
| `bad_json`, `unknown_action`, `missing_id`, `bad_name`, `bad_path`, `writes_only_allowed_under_devices`, `use_post` | A bug: stops and shows the code |
| `too_large`, `outside_sync_folder` | Skips that file, lists it under *Files not imported*, carries on |
| anything else, network errors | `Result.retry()`, with exponential backoff from 30 s, up to 5 attempts per run |
| a non-JSON answer | Stops, shows "That URL isn't the relay. Check it ends in /exec." |

## In the app

| Part | File |
|---|---|
| Relay client (`SyncRemote` interface, `DriveRelay` on OkHttp) | `app/.../sync/DriveRelay.kt` |
| Settings (separate DataStore file `sync`, not in cloud backups) | `app/.../sync/SyncSettings.kt` |
| Sync state, one row per Drive file (`sync_files`, Room schema 4) | `app/.../data/db/Entities.kt` (`SyncFileEntity`) |
| One sync run: pull, push, errors | `app/.../sync/SyncEngine.kt` |
| Progress document | `app/.../sync/ProgressExport.kt` |
| WorkManager worker and triggers | `app/.../sync/SyncWorker.kt`, `SyncScheduler.kt` |
| Settings screen | `app/.../ui/sync/` |

**A sync run:**

1. If sync is off or not filled in, it does nothing.
2. It takes a process-wide mutex, so a scheduled run and **Sync now** never overlap.
3. **Pull:**
   1. It lists `packs/` once and keeps the `.studypack.json` and `.pdf` files that are new or
      whose `modified` time or `size` changed since the row recorded.
   2. It downloads PDFs first, then packs. Each download is written to `cache/sync/` under a
      temporary name, then renamed.
   3. It hands the batch to `ImportCoordinator.importDownloaded`. That is the same queue and
      code as the Import button, so the same validator, LaTeX checks and version handling run.
      Within a batch, packs are imported before PDFs, so a PDF named in a pack's `pack.notes`
      attaches to that pack's module.
   4. Sync never asks the user anything:
      - The same or an older version is kept unchanged.
      - A PDF with no known module is marked *waiting*. It isn't downloaded again until a pack
        that lists it has been imported, or its module exists.
   5. Only after the import does the sync state row get updated. A killed run simply repeats.
      A file that fails gets its error recorded, and the others carry on.
4. **Push:** it builds the progress document and hashes it, leaving out `exportedAt`. If the
   hash differs from the last upload, it calls `put("devices/<device>", "progress.json", …)`
   and saves the hash. Changing the URL or device name uploads again.
5. It records the time and a summary ("1 pack added, progress uploaded") for the settings
   screen.

**When it runs:**

- Every hour (`drive-sync`, UPDATE), on `UNMETERED` (Wi-Fi only) or `CONNECTED`. It is
  scheduled from `Application.onCreate` and again whenever the settings change.
- Once (`drive-sync-now`, KEEP) when the app comes to the foreground (at most every 5 minutes)
  and when a quiz finishes.
- **Sync now** replaces any queued one-off run, with no network constraint, so with no
  connection it fails at once with a network error and retries.
- Turning sync off cancels both.
- No expedited work is used.

**Rules kept:**

- Nothing is deleted because it left Drive. A pack deleted in the app stays deleted until its
  Drive file changes.
- The manual Import flow is unchanged, apart from one thing that can only help: an unexpected
  error while importing a file is now reported as a failed import instead of stopping the
  import queue.
- The URL, token and file contents are never logged, and the settings screen's error messages
  never include the URL.

## Progress file

```json
{
  "format": "studypack-progress", "schemaVersion": 1,
  "exportedAt": "2026-11-30T18:00:00Z", "device": "pixel-8", "appVersion": "1.5.0",
  "packs": [{"packId": "ee4104-ct4", "packVersion": "1.1.0", "title": "…", "moduleCode": "EE4104",
             "importedAt": 1764500000000,
             "questions": [{"id": "sigmoid-003", "seen": 4, "wrong": 1, "dontKnow": 0,
                            "lastAnsweredAt": 1764500000000, "lastCorrect": true}]}],
  "sessions": [{"moduleCode": "EE4104", "packIds": ["ee4104-ct4"], "mode": "BENCH_DEMO",
                "examMode": false, "startedAt": 0, "endedAt": 0, "total": 25, "answered": 25,
                "correct": 21, "dontKnow": 1, "seed": 7, "perTopic": [{"topicId": "…", "correct": 3, "answered": 4}]}],
  "notes": [{"moduleCode": "EE4104", "fileName": "EE4104-ct4-overview.pdf", "pageCount": 30,
             "lastPage": 12, "speedReadWord": 4810}]
}
```

- Keys are pack, question and file IDs, never database row IDs.
- Times are epoch milliseconds, except `exportedAt`.
- `dontKnow` counts "Don't know" skips since the question was last answered right.
- A quiz still on screen isn't included until it ends.
- Restoring from this file is not built yet. If it is added, it should be a button, and should
  merge by taking the newer `lastAnsweredAt` per question.

## Why a relay and not the Drive API

Calling Drive directly would need:

- a Cloud project and an Android OAuth client tied to the signing key;
- Credential Manager plus `AuthorizationClient`;
- the *restricted* `drive` scope, because with `drive.file` the app only sees files it created
  itself.

Unverified apps lose that permission every 7 days in testing, or show a warning screen and
are capped at 100 users. For a two-phone setup the relay avoids all of that. If StudyPack is
ever released with per-user Drives, only `DriveRelay` needs replacing. `SyncEngine`, the sync
state table and the importer wiring stay as they are.

## Relay changes

None are needed: the app matches the deployed relay as it is. One optional change would make
future changes to the relay easier to detect. It adds a version number to `ping`, and the app
ignores fields it doesn't know:

```diff
-      case 'ping': return json_({ ok: true, root: root_().getName(), now: Date.now() });
+      case 'ping': return json_({ ok: true, root: root_().getName(), now: Date.now(), version: 1 });
```

(Paste into Apps Script, then Manage deployments → edit → New version, which keeps the URL.)
