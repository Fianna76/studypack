# Play together (group game)

A host runs a quiz on one screen (a laptop on a projector, or a phone or tablet). Everyone else joins from their own
phone or laptop and votes on each question, Kahoot-style. Players need nothing installed: they scan the QR code or
type the address into a browser.

- **Host:** the StudyPack desktop app or the Android app. On the quiz setup screen, choose the pack, length and
  topics as for a normal quiz, then tap **Play together**.
- **Players:** any browser. On the same network they use the host's local address; on any other network (eduroam,
  mobile data) they use the online room's code, once a relay is set up (see [Online rooms](#online-rooms-eduroam)).
  **Join a game** in the apps takes a room code or an address and plays the game inside the app (Android in a
  web view, desktop in a frame, with **Open in browser** if it doesn't load there). **Leave** takes the player out of
  the game (the host's lobby drops them) and back to the library, ready to join another.

## How a game goes

1. **Lobby.** The host's screen shows a QR code and an address such as `192.168.1.23:8765`. Players open it, type a
   name, and appear on the host's screen.
   - **The first player to join is the game's host (👑).** From their phone they can pick the time per question (10,
     20, 30 or 60 s; 30 s by default), **Start game**, **Reveal now** during a question, **Next** after the reveal and
     the leaderboard, **End game**, and **Hand over host** to another player.
   - Everyone else sees who the host is.
   - If the host is removed, the next player who joined takes over.
   - The screen running the app can do all of this too, and can remove a player or make someone else the host.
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
4. **Leaderboard** between questions.
5. **Moving on.** The reveal and the leaderboard each move on by themselves after **30 s**. Everyone sees a "Next in
   12 s" countdown, and the host can go sooner.
6. **Final results:** a podium, the full ranking, how often the group's choice was right, and **a review of every
   question**. Tap one to see its options with the votes, the right answer, the group's choice, the explanation and
   the say-it line. On each player's phone the review also marks what they answered.

7. **Another quiz, same lobby.** After the final results the host's screen offers **Play another quiz**: pick a
   module or pack, set it up as usual (topics, slider), and **Use in the lobby**. Its lobby opens on everyone's
   screen with the same players, the same host and the same time per question; scores start again from 0. Nobody
   needs to scan or type anything again, so keep the player page open after a game. **Change quiz** in the lobby does
   the same before a game starts, and **Queue next quiz** during one sets up the next quiz now: when this one ends,
   **Open the lobby for …** opens it.

**Scoring:** a right answer is worth 1,000 points if instant, falling to 500 at the buzzer, plus 100 for each answer
in a row after the first (at most +500). A wrong answer or no answer scores 0 and ends the streak.

Players can join late (they start on 0) and can reload or lose signal: their ID is kept in the browser, so they come
back with their name and score. The right answer is never sent to players while a question is open.

Group games don't change anyone's answer history or scores in the app.

## Network

The host's app runs a small web server on port **8765** (or the next free one up to 8775) on every network the
device is on. Players must be able to reach it:

- **Same Wi-Fi:** works at home and on most hotspots.
- **Campus and corporate Wi-Fi (eduroam and similar) block devices from reaching each other** ("client
  isolation"). Use an [online room](#online-rooms-eduroam) there. Without one, turn on the host phone's **hotspot**
  (or a laptop's) and have everyone join that network.
- **Windows** asks once whether StudyPack may accept connections. Allow it on **private networks**. **macOS** may ask
  too.

Anyone on the same network who opens the address can join while the game runs. The server stops when the host leaves
the game screen.

## Online rooms (eduroam)

On eduroam only ports 22, 80, 443 and 8443 go out, and devices can't reach each other at all. So the apps can also
host through a **relay**: a small Cloudflare Worker ([`relay/`](../relay/README.md)) that everyone reaches over
HTTPS (port 443).

How it works:
- The host's app opens a WebSocket to the relay, sends the game's state over it and receives the players' events.
- Players open `https://<relay>/r/<CODE>`. That is the same player page and the same API as on a local network,
  just under `/r/<CODE>`.
- The game logic stays in the host's app.

When a relay is set, every game gets both:
- an online room, with a 5-letter code and a QR code, shown as **Join from any network**;
- the local server.

If the relay can't be reached, the lobby says so and the local network still works.

Setting the relay:
- **Deploy it:** once; see [relay/README.md](../relay/README.md).
- **Per device:** paste its address into **Online relay address** in a game's lobby (it shows while none is set).
- **For all installs:** put it in `game/relay.json` and rebuild.

## Protocol

| Request | Body / answer |
|---|---|
| `GET /` | the player page (`game/web/player/index.html`) |
| `GET /katex.js` | KaTeX, for formulas on the player page |
| `POST /api/join` | `{"id": "<16 hex digits>" or null, "name": "…"}` → `{"id": "…"}`. The server makes an ID if none was given. |
| `POST /api/answer` | `{"id", "q": <question index>, "choice": 0–3}` → 204. Only the first answer to the open question counts. |
| `POST /api/control` | `{"id", "action": "start"\|"reveal"\|"next"\|"end"\|"hold"\|"resume"\|"transfer"\|"duration", "to"?: <player id>, "durationMs"?: …}` → 204. Only the host player's controls count. |
| `GET /api/events?id=…` | Server-Sent Events. The latest state at once, then every change, as `data: <public state JSON>`. A `: ping` comment every 15 s. |

Bodies are JSON sent as `text/plain` (at most 4 KB). The server passes joins and answers to the host's game logic,
and broadcasts what it returns. Public state (`v: 2`):

```json
{"v":1, "title":"…", "phase":"lobby|question|reveal|leaderboard|end", "q":0, "total":12,
 "durationMs":30000, "remainingMs":13450, "nextInMs":0, "held":false, "hostId":"<player id>",
 "players":[{"id","name","score","answered"}],
 "question":{"prompt","options":["…","…","…","…"],"topic"} | null,
 "reveal":{"correct","counts":[2,5,0,1],"groupChoice":1|null,"groupRight","rightCount","answeredCount",
           "explanation","sayIt","answers":{"<id>":1},"points":{"<id>":870},"streaks":{"<id>":2}} | null,
 "leaderboard":[{"id","name","score","rank"}],
 "summary":{"groupRightCount","questions":[{"prompt","topic","options","correctIndex","correct","counts","groupChoice",
            "groupRight","rightCount","answeredCount","explanation","sayIt","answers":{"<id>":1}}]} | null}
```

`hold` keeps the reveal or leaderboard up for discussion: `held` is true and `nextInMs` 0 until the host moves on
(`next`, which ends the hold) or sends `resume`, which runs on with the time that was left. Hosts from before this
send no `held`, and the player page then shows no hold button.

## Code

| | Desktop | Android |
|---|---|---|
| Game logic | `desktop/src/game/engine.ts` | `app/.../game/GameEngine.kt` (a port) |
| Server | `desktop/src-tauri/src/game.rs` (Rust, std only) | `app/.../game/GameServer.kt` (plain sockets) |
| Host screens | `desktop/src/ui/game.tsx`, `desktop/src/game/host.ts` | `app/.../ui/game/` |
| Player page | `game/web/player/` (shared) | the same, packaged as `assets/player/` |
| Online rooms | `desktop/src/game/relay.ts` | `app/.../game/RelayConnection.kt`, `GameSettings.kt` |
| Relay | `relay/src/index.ts` (Cloudflare Worker, shared) | |

`game/fixtures/scenario.json` is a scripted game with the expected state after every step. The desktop engine tests
write it, and the Android engine replays it (`GameEngineTest`), so both hosts behave identically.

**Tests:**
- engine unit tests on both sides;
- both servers over real sockets;
- `desktop/tests/game-e2e.mjs`: three phones play a whole game against a reference host;
- `desktop/tests/game-host-e2e.mjs`: the desktop host screens with player browsers joining.
- `relay/tests/relay.test.mjs`: the relay's routes and room ownership.
- `desktop/tests/online-e2e.mjs`: a whole game through the relay, with the local server off.
- `RelayConnectionTest` and `RelayLiveTest`: the Android app against a fake relay and a real one.
