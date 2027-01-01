# Web Demo Online Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Anybody can open the demo on the internet: the page on Vercel, the server on the Raspberry Pi 5.

**Architecture:** The same setup as chatgpt-lab and ticketmaster-lab, which already run on this Pi: one compose file per lab, and one shared Cloudflare Tunnel. One difference: the page opens its WebSockets straight to the tunnel's address and does not go through Vercel.

```
browser --- https ---> Vercel                                     the page (static files)
        --- wss -----> whatsapp-api.daewonstudio.com (Cloudflare)
                         --> tunnel pi-labs --> whatsapp:8080 on the Pi --> Postgres, Redis
```

**Tech Stack:** Docker Compose, cloudflared (already running), Vercel, Vite env file.

**Spec:** `docs/superpowers/specs/2026-12-29-web-demo-design.md` (part 3 of its "Order")

## Global Constraints

- **Cost: $0 a month.** Cloudflare free plan (WebSockets work on all plans), Vercel Hobby (free, 100 GB a month). Never pick a paid plan.
- The Pi's user and address, the database password and the tunnel token never go into the repo, a PR or a log. Docs write `user@pi-address`.
- `DEMO=true` on the Pi. Without it, a public server has no limits.
- Do not stop, restart or change the other labs, their tunnel, or the Pi's settings.
- No load tests against the Pi, Cloudflare or Vercel. A few visitors at a time only.
- Ids stay within the server's limit of 40 code points.
- Plain ASCII docs, short sentences, one command per code block.

## Review Focus

1. A tab that still holds `ana#4821` from before: starts fresh, no broken page (Task 1).
2. The longest name plus 6 digits at 390 px: nothing scrolls sideways (Task 1).
3. After a Pi reboot, the app can start before Postgres and Redis: it must come up by itself (Task 2).
4. Two labs on one tunnel network: no second service called `app`, and the other labs still answer (Tasks 2, 3).
5. Cloudflare may close a WebSocket at any time: the page reconnects and nothing is lost (Task 4).

## Choices made here

| What | Choice | Why |
| --- | --- | --- |
| Server address | `whatsapp-api.daewonstudio.com` | Same pattern as the other two labs |
| Page to server | Direct, `wss://` | One hop less. The server already accepts every origin, and there is no login to protect |
| Where the address lives | `web/.env.production`, in git | It is public anyway, and a change gets a review. `npm run dev` does not read it |
| Port on the Pi | `127.0.0.1:8082` | 8080 and 8081 are taken. Only for health checks on the Pi itself |
| Service name | `whatsapp` | `app` belongs to chatgpt-lab on the shared network |

---

### Task 1: Six digits

**Files:** Modify `web/src/names.ts`, `web/src/lab.ts`; tests `web/src/names.test.ts`, `web/src/lab.test.ts`; docs `docs/decisions/0008-web-demo.md`, the spec, `docs/web-demo.png`.

**Interfaces:** Produces `withNumber(name)` -> `ana#100000` to `ana#999999`. Signatures do not change.

- [ ] **Step 1: Failing tests**
  - `withNumber('ana', () => 0)` is `ana#100000`; with `() => 0.9999999` it is `ana#999999`.
  - The family emoji (7 code points) 20 times: `cleanName` keeps 4 of them; with the number at most 40 code points.
  - `lab.test.ts`: new ids match `/^ana#\d{6}$/` and `/^robo#\d{6}$/`.
  - `lab.test.ts`, new test `users saved with an old 4-digit number are dropped`: storage holds `{"users":["ana#4821"],"bot":null}` -> no users, no error.
- [ ] **Step 2:** `npm --prefix web test` -> these fail, the rest pass.
- [ ] **Step 3:** `MAX_CODE_POINTS = 33` (40 minus `#` and 6 digits), `withNumber`, and the pattern in `Lab.load()`.
- [ ] **Step 4:** `npm --prefix web test` and `npm --prefix web run build` pass.
- [ ] **Step 5: Real browser**, 1280 and 390 px, a name of 20 `W`: no sideways scroll, GO OFFLINE still readable. Retake `docs/web-demo.png`.
- [ ] **Step 6:** Docs: "1 in 9000" becomes "1 in 900,000"; the sentence that explains the number shows `ana#482193`. Commit: `Web demo: six digits after the name`.

### Task 2: Files for the Pi and for Vercel

**Files:** Create `deploy/pi/compose.yaml`, `web/vercel.json`, `web/.env.production`, `docs/deploy-pi.md`. Modify `docs/decisions/0008-web-demo.md`, `README.md`, `CLAUDE.md` (the "Deploy" line).

**Interfaces:** Produces service `whatsapp` (port 8080 inside), image `whatsapp-lab`, folder `~/labs/whatsapp-lab` on the Pi, port 8082 on the Pi.

- [ ] **Step 1:** `deploy/pi/compose.yaml`, copied from `ticketmaster-lab/deploy/pi/compose.yaml` with these differences and nothing else: project name and image `whatsapp-lab`; service `whatsapp`; port `127.0.0.1:8082:8080`; database `lab`; `DEMO: "true"` in place of `EVENT_RENAME_ENABLED`; comments that fit. The tunnel network stays `chatgpt-lab_default`.
- [ ] **Step 2: Try it on the laptop** under another project name, with an override file in the scratch folder that renames the tunnel network, so that no container or network of yours is touched.
  - `/actuator/health` on 8082 says `UP`.
  - `userId` of 41 letters is refused: `DEMO` is on.
  - Start the app with Postgres and Redis stopped, then start those two: health is `UP` within 60 s with no help.
  - Postgres and Redis have no open port.
- [ ] **Step 3:** `web/.env.production`: `VITE_WS_URL=wss://whatsapp-api.daewonstudio.com/ws`. `web/vercel.json`: as in ticketmaster-lab, without `rewrites`.
- [ ] **Step 4:** `npm --prefix web run build`, then `grep -c whatsapp-api.daewonstudio.com web/dist/assets/*.js` -> 1. `npm --prefix web run dev` still talks to `localhost:8080`.
- [ ] **Step 5:** `docs/deploy-pi.md`, same order as the other labs: what it is, deploy, check, make it public, measured, good to know, stop. "Good to know" also says: the page and the server are deployed separately, so a change to both needs both; Redis `seq:` keys are never deleted, and if its 128 MB ever fill up, `docker compose restart redis` empties it.
- [ ] **Step 6:** ADR-0008: a table for "where the server runs" (Render free / **Pi**) and one for "how the page reaches it" (through Vercel / **directly**). README and CLAUDE.md point to `docs/deploy-pi.md`. Commit: `Web demo: run it on the Pi and on Vercel`.

### Task 3: On the Pi, still private

Needs Daewon's OK for the Pi's address first. Nothing is public after this task.

- [ ] **Step 1: Look only:** `docker ps`, `docker network ls`, `free -h`, `df -h /`, port 8082. Expected: both labs up, network `chatgpt-lab_default`, 8082 free, at least 1 GB memory and 3 GB disk free. Anything else: stop and ask.
- [ ] **Step 2:** Build the image on the Mac, copy it, make `.env` with a random password, copy the compose file, `docker compose up -d`, as written in `docs/deploy-pi.md`.
- [ ] **Step 3: Check:** health `UP` on the Pi; through a private SSH tunnel, two users chat and a message sent while one is offline arrives; the other two labs' public health addresses still say `UP`.
- [ ] **Step 4:** Put app start time and memory into `docs/deploy-pi.md`. Commit: `Web demo: what the Pi measured`.
- [ ] **Step 5:** One fresh reviewer for the whole branch, fix what matters, then ask Daewon to push and open the PR.

### Task 4: Public, after the PR is merged

- [ ] **Step 1 (Daewon, browser):** Cloudflare, tunnel `pi-labs`, Routes, Add route, Published application: subdomain `whatsapp-api`, domain `daewonstudio.com`, service URL `http://whatsapp:8080`. This makes the server public.
- [ ] **Step 2:** `https://whatsapp-api.daewonstudio.com/actuator/health` says `UP`. A WebSocket stays open for 3 minutes without a chat message.
- [ ] **Step 3 (Daewon, browser):** Vercel, import `whatsapp-lab`, Root Directory `web`, project name `whatsapp-lab-web`, Hobby plan.
- [ ] **Step 4: The live page in a real browser**, 1280 and 390 px: two users chat; offline, 3 messages, online, all 3 arrive once; the bot answers, leaves and returns; refresh keeps users; no errors in the console. Restart only the `whatsapp` container: the page reconnects by itself and a message waiting for an offline user still arrives.
- [ ] **Step 5 (Daewon):** open it on a real phone, not on the home Wi-Fi.
- [ ] **Step 6:** A small PR: the live link in `README.md`, and the time for one message through Cloudflare in `docs/deploy-pi.md`.

**To take it down:** delete the route in Cloudflare (at once), then `docker compose down` on the Pi.

**Not in this plan:** the entry on daewonkim.com (part 4).
