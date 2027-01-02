# Put the web demo online

The server runs on a Raspberry Pi at home, the page on Vercel. Both on free plans: $0 a month.

```
browser --- https ---> Vercel                                    the page (web/)
        --- wss -----> whatsapp-api.daewonstudio.com (Cloudflare)
                         --> tunnel --> the app on the Pi --> Postgres, Redis
```

The Pi opens no port to the internet: `cloudflared` dials out. It belongs to
[chatgpt-lab](https://github.com/dw2kim/chatgpt-lab), which must be running on the Pi first. All labs
share its network and its one Cloudflare Tunnel.

The page talks straight to the server, not through Vercel. Its address is in `web/.env.production`.

## The server (Terminal 2, on the laptop, repo root)

The image is built on the laptop (an Apple silicon Mac builds for the Pi's CPU type, arm64).
Set `PI` to your own user and address:

```bash
PI=user@pi-address
```

```bash
docker build -t whatsapp-lab .
```

```bash
docker save whatsapp-lab | gzip -1 | ssh "$PI" docker load
```

First time only: make the folder and a random database password, which stays on the Pi:

```bash
ssh "$PI" 'mkdir -p ~/labs/whatsapp-lab && cd ~/labs/whatsapp-lab && [ -f .env ] || (umask 077; echo "DB_PASSWORD=$(openssl rand -hex 24)" > ~/labs/whatsapp-lab/.env)'
```

```bash
scp deploy/pi/compose.yaml "${PI}:labs/whatsapp-lab/"
```

```bash
ssh "$PI" 'cd ~/labs/whatsapp-lab && docker compose up -d'
```

A new version: build, copy, and `up -d` again. The data stays.

## Check it

```bash
ssh "$PI" curl -s localhost:8082/actuator/health
```

Expected, about 15 seconds after the start: `{"groups":["liveness","readiness"],"status":"UP"}`.

To chat with it before it is public, open a private way in and leave it running (Terminal 1; set
`PI` there too):

```bash
ssh -N -L 8082:127.0.0.1:8082 "$PI"
```

Terminal 2, repo root:

```bash
java client/ChatClient.java alice ws://localhost:8082
```

Expected: `connected as alice. Type a JSON command and press Enter.`, then `{"type":"synced",...}`.

## Make it public (browser, once)

1. Cloudflare dashboard, tunnel `pi-labs`, Routes, Add route, Published application: subdomain
   `whatsapp-api`, domain `daewonstudio.com`, service URL `http://whatsapp:8080`. Saving it makes the
   server public at once.
2. Vercel: import this repo with root directory `web`. Live at https://whatsapp-lab-web.vercel.app

```bash
curl -s https://whatsapp-api.daewonstudio.com/actuator/health
```

Expected: `{"groups":["liveness","readiness"],"status":"UP"}`.

## Measured (Pi 5, 2027-01-01)

| What | Result |
| --- | --- |
| App start | 8 s |
| One message, from send to arrival, 10 times, through the private way in | 19-91 ms |
| The same through Cloudflare | 26-150 ms |
| One connection through Cloudflare | still open after 190 s |
| App restarted while the page was open | the page was back by itself after 17 s, and the waiting message arrived |
| Memory after a few chats | app 209 MB, Postgres 59 MB, Redis 6 MB |
| The other two labs during all this | no restart |

## Good to know

- **No login.** `DEMO=true` sets the limits for strangers, and deletes everything older than a day:
  [the design](superpowers/specs/2026-12-29-web-demo-design.md) has the table.
- **The page and the server are deployed separately.** A merge to `main` updates the page. The server
  changes only when you run the commands above. Do the server first when a change needs both.
- **The app's service is called `whatsapp`, not `app`.** chatgpt-lab's app is called `app` on the shared
  network; two with the same name would get each other's visitors.
- **After a reboot** everything starts by itself. If the app is faster than Postgres or Redis, it stops
  and Docker starts it again until they are there.
- **Home power or internet down:** the page loads and says it is waking up the server.
- **Redis** keeps one small counter per user who ever got a message (`seq:` keys). They are never deleted.
  If its 128 MB ever fill up: `docker compose restart redis` empties it, and nothing stored is lost.
- **"The demo is full"** (50,000 messages and chats): it has room again after a day. At once:
  `docker compose down -v`, then `docker compose up -d`. That deletes every chat.
- **Out of memory:** one user may have all 50,000 messages waiting, and the server loads them in one
  go. A few of those at once are too much for it. It then stops, and Docker starts it again.
- **No backups.** Demo data only. No load tests against the Pi, Cloudflare or Vercel.

## Stop

Delete the route in Cloudflare: nobody can reach it any more. Then:

```bash
ssh "$PI" 'cd ~/labs/whatsapp-lab && docker compose down'
```

`down -v` also deletes the data.
