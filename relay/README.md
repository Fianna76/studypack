# StudyPack relay (online rooms)

Campus Wi-Fi such as **eduroam** stops devices on it from reaching each other, so players can't open a game hosted on
another person's laptop or phone. The relay fixes that: the host's app and the players' browsers all connect *out*
to the relay over HTTPS (port 443, which eduroam allows), and the relay passes the game between them. Players can be
on eduroam, another Wi-Fi, or mobile data: anyone with the room code can join.

The relay is a small [Cloudflare Worker](https://developers.cloudflare.com/workers/) with one Durable Object per
room. It runs no game logic and keeps almost nothing (see *Privacy* below). Cloudflare's **free plan** is enough for
a class: 100,000 requests a day.

## Deploy it (once, about 10 minutes)

You need a free Cloudflare account and [Node.js](https://nodejs.org) 20 or newer (the LTS installer is fine).

1. Get this folder. Either `git clone` the repository, or download it
   as a ZIP from GitHub (**Code → Download ZIP**) and unzip it.
2. Open a terminal (on Windows, **PowerShell**) in the `relay` folder:

   ```bash
   cd studypack/relay
   ```

3. Install the tools:

   ```bash
   npm install
   ```

4. Sign in to Cloudflare. A browser window opens: log in (or sign up) and click **Allow**.

   ```bash
   npx wrangler login
   ```

5. Deploy:

   ```bash
   npm run deploy
   ```

   The first time, Wrangler may ask you to pick a `workers.dev` subdomain. It ends by printing the relay's address,
   for example `https://studypack-relay.your-name.workers.dev`.

6. Check it: open `https://studypack-relay.your-name.workers.dev/health` in a browser. It should show
   `{"ok":true,"service":"studypack-relay"}`.

## If your network blocks workers.dev

Some campus networks (the University of Galway's, for one) block every `*.workers.dev` address, so the relay's own
address doesn't load there even though port 443 is open. [`pages/`](pages/) is a tiny Cloudflare Pages site that passes
every request, WebSockets included, to the Worker through a service binding, so the relay is also reachable at a
`*.pages.dev` address. Deploy it once, after the Worker, from the same Cloudflare account:

```bash
cd studypack/relay/pages
npx wrangler pages project create studypack-relay --production-branch main
npx wrangler pages deploy
```

Then use `https://studypack-relay.pages.dev` (or the name you gave the project) as the relay's address.

## Use it in the apps

- **Right away, with the apps you have:** host a game (**Play together**). In the lobby, paste the relay's address
  into **Online relay address** and save it. From the next game on, the lobby shows **Join from any network** with a
  QR code and a 5-letter room code. Each host device needs this once.
- **Built in:** put the address in [`game/relay.json`](../game/relay.json) (`"url"`) and rebuild the apps. Then every
  install uses it with no setup.

Players either scan the QR code, open `https://<relay>/r/<CODE>`, or go to `https://<relay>` and type the code. In
the apps, **Join a game** takes the room code too.

The local network server still runs alongside, so players on the same Wi-Fi can join either way, and a game works
with no internet when there's no relay.

## Privacy

The relay stores, per room, only the host's room secret (so no one else can take over the room), and forgets the room
a day after its last use. The game's state (the questions, player names, answers and scores) passes through it in
memory and is never written to storage. Cloudflare's standard request logs apply. Whoever deploys the relay runs it
on their own Cloudflare account.

## Develop

```bash
npm run dev        # http://127.0.0.1:8787
npm test           # against the dev server (RELAY=… to test another)
```

Then point an app at `http://127.0.0.1:8787` as its relay. `desktop/tests/online-e2e.mjs` plays a whole game through
it, and `RELAY_URL=http://127.0.0.1:8787 ./gradlew :app:testDebugUnitTest` runs the Android app's live relay test.

How it works:
- **Host:** opens a WebSocket to `/room/<CODE>/host?secret=<S>`. The first connection claims the room. Only that
  secret can host it afterwards, reconnects included.
- **Players:** use the same API as on a local network, under `/r/<CODE>/api`.

The details are in [`src/index.ts`](src/index.ts) and [docs/GROUP_GAME.md](../docs/GROUP_GAME.md).
