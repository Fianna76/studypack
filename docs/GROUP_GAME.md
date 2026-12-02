# Play together (group game)

A host runs a quiz on one screen (a laptop on a projector, or a phone or tablet). Everyone else joins from their own
phone or laptop and votes on each question, Kahoot-style. Players need nothing installed: they scan the QR code or
type the address into a browser.

- **Host:** the StudyPack desktop app or the Android app. On the quiz setup screen, choose the pack, length and
  topics as for a normal quiz, then tap **Play together**.
- **Players:** any browser on the same network. The Android app's ⋮ → **Join a game** just opens the address in the
  browser.

## How a game goes

1. **Lobby.** The host's screen shows a QR code and an address such as `192.168.1.23:8765`. Players open it, type a
   name, and appear on the host's screen. The host can remove a player and pick the time per question (10, 20, 30 or
   60 s), then **Start game**.
2. **Question.**
   - Everyone sees the question and four coloured answers (▲ ◆ ● ■).
   - A player's first tap counts.
   - The host's screen counts down and shows how many have answered.
   - The question closes when time is up or everyone has answered. **Reveal now** closes it early.
3. **Reveal.**
   - The right answer, how many voted for each option, and **the group's choice**: the most-voted option, or "split"
     on a tie. The group is right when its choice is the right answer.
   - The explanation and say-it line.
   - Each phone shows *Right! +870*, *Not this time* or *Time's up*, and any streak.
4. **Leaderboard** between questions. **Final results** at the end: a podium and the full ranking, plus how often
   the group's choice was right, per question.

**Scoring:** a right answer is worth 1,000 points if instant, falling to 500 at the buzzer, plus 100 for each answer
in a row after the first (at most +500). A wrong answer or no answer scores 0 and ends the streak.

Players can join late (they start on 0) and can reload or lose signal: their ID is kept in the browser, so they come
back with their name and score. The right answer is never sent to players while a question is open.

Group games don't change anyone's answer history or scores in the app.

## Network

The host's app runs a small web server on port **8765** (or the next free one up to 8775) on every network the
device is on. Players must be able to reach it:

- **Same Wi-Fi:** works at home and on most hotspots.
- **Campus and corporate Wi-Fi (eduroam and similar) often block devices from reaching each other** ("client
  isolation"). If players can't open the address, turn on the host phone's **hotspot**, or a laptop's, and have
  everyone join that network. Mobile data isn't used: the game runs entirely on the local network, with no internet
  needed.
- **Windows** asks once whether StudyPack may accept connections. Allow it on **private networks**. **macOS** may ask
  too.

Anyone on the same network who opens the address can join while the game runs. The server stops when the host leaves
the game screen.

## Protocol

| Request | Body / answer |
|---|---|
| `GET /` | the player page (`game/web/player/index.html`) |
| `GET /katex.js` | KaTeX, for formulas on the player page |
| `POST /api/join` | `{"id": "<16 hex digits>" or null, "name": "…"}` → `{"id": "…"}`. The server makes an ID if none was given. |
| `POST /api/answer` | `{"id", "q": <question index>, "choice": 0–3}` → 204. Only the first answer to the open question counts. |
| `GET /api/events?id=…` | Server-Sent Events. The latest state at once, then every change, as `data: <public state JSON>`. A `: ping` comment every 15 s. |

Bodies are JSON sent as `text/plain` (at most 4 KB). The server passes joins and answers to the host's game logic,
and broadcasts what it returns. Public state (`v: 1`):

```json
{"v":1, "title":"…", "phase":"lobby|question|reveal|leaderboard|end", "q":0, "total":12,
 "durationMs":20000, "remainingMs":13450,
 "players":[{"id","name","score","answered"}],
 "question":{"prompt","options":["…","…","…","…"],"topic"} | null,
 "reveal":{"correct","counts":[2,5,0,1],"groupChoice":1|null,"groupRight","rightCount","answeredCount",
           "explanation","sayIt","answers":{"<id>":1},"points":{"<id>":870},"streaks":{"<id>":2}} | null,
 "leaderboard":[{"id","name","score","rank"}],
 "summary":{"groupRightCount","questions":[{"prompt","correct","rightCount","answeredCount","groupRight"}]} | null}
```

## Code

| | Desktop | Android |
|---|---|---|
| Game logic | `desktop/src/game/engine.ts` | `app/.../game/GameEngine.kt` (a port) |
| Server | `desktop/src-tauri/src/game.rs` (Rust, std only) | `app/.../game/GameServer.kt` (plain sockets) |
| Host screens | `desktop/src/ui/game.tsx`, `desktop/src/game/host.ts` | `app/.../ui/game/` |
| Player page | `game/web/player/` (shared) | the same, packaged as `assets/player/` |

`game/fixtures/scenario.json` is a scripted game with the expected state after every step. The desktop engine tests
write it, and the Android engine replays it (`GameEngineTest`), so both hosts behave identically.

**Tests:**
- engine unit tests on both sides;
- both servers over real sockets;
- `desktop/tests/game-e2e.mjs`: three phones play a whole game against a reference host;
- `desktop/tests/game-host-e2e.mjs`: the desktop host screens with player browsers joining.
