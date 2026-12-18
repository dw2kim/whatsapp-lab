# Kickoff: start a new topic

About 15 minutes before step 1.

## 1. Make the repo

1. On GitHub, open this template repo and click **Use this template** -> **Create a new
   repository**.
2. Name it `<topic>-lab` (e.g. `chat-lab`, `url-shortener-lab`, `rate-limiter-lab`).
3. Clone it:

```bash
git clone https://github.com/<you>/<topic>-lab.git
```

```bash
cd <topic>-lab
```

4. Check the empty app runs (see "Run the empty app" in `README.md`).
5. Export the source design (e.g. the Hello Interview breakdown, as PDF or text, under your
   own account) and save it as `source/<topic>.pdf`. It stays on your machine: `source/` is
   git-ignored. Or attach it in the chat in step 2.

## 2. Paste this to Claude (Claude Code, in the new repo)

Fill in the `<...>` and send it (attach the PDF if it is not in `source/`):

```
New system design lab from the template. Topic: <topic, e.g. "Design WhatsApp">.
Source design: source/<topic>.pdf (attached / in the repo folder). Original link: <URL>.

Follow CLAUDE.md. Do only kickoff + step 1 (paper, no code):
1. Replace every TODO(topic) in CLAUDE.md, AGENTS.md, README.md and docs/ for this topic.
2. Write docs/design/01-05 from the source using the map in KICKOFF.md section 3, in our
   own words (a summary, never a copy), plain ASCII. Never commit the source file.
3. Name the invariant: the one hard property this system must never break.
4. Propose the step plan (paper, naive, break it, fix 2-3 ways, deep dives) in
   docs/design/00-approach.md and the README step table.
5. Write docs/steps/step-01-the-problem.md with 3 multiple-choice questions.
6. Rename "lab" to the topic in render.yaml, infra/aws/variables.tf and compose.yaml only
   if I ask; the default names work as they are.
Open a PR on branch step-01-the-problem. Do not start step 2.
```

## 3. Where each part of the source goes

A Hello Interview breakdown has the same sections every time. They map onto our docs:

| Source section | Our file | What we keep |
| --- | --- | --- |
| Functional requirements (above / below the line) | `docs/design/01-requirements.md` | top 3 + below the line |
| Non-functional requirements (incl. scale numbers) | `docs/design/01-requirements.md` | top 3, CAP choice, our laptop-sized numbers |
| Core entities | `docs/design/02-core-entities.md` | entities, key fields, status values |
| API / system interface | `docs/design/03-api.md` | endpoints, then how later steps change them |
| High-level design (one FR at a time) | `docs/design/04-high-level-design.md` | each FR's simple design + the final diagram |
| Potential deep dives (bad / good / great) | `docs/design/05-deep-dives.md` | one section per deep dive, options table, what we will measure |
| What is expected at each level (mid / senior / staff) | `docs/design/00-approach.md` | one short note; it guides how deep the steps go |
| Deep dives -> runnable steps | `docs/design/00-approach.md` + README step table | the step plan |

Not everything becomes a step: each deep dive is either **built and measured**, **built
simpler** (say how), or **notes only** (say why). Write which, per row, in `00-approach.md`.

## 4. Things to decide in step 1 (Claude will ask or propose)

| Question | Ticketmaster example |
| --- | --- |
| What is the one hard property (the invariant)? | A ticket is sold at most once |
| What does "break it" look like under load? | 200 buyers, 20 seats -> 28-42 sold |
| Which 2-3 fixes will we compare? | Row lock vs optimistic version vs conditional update |
| Which non-functional requirements become deep dives? | Holds, flash-sale queue, cache, search |
| What is below the line (not built)? | Payments, admin, booking history |

## 5. Topic ideas, with their invariant

| Topic | Invariant | "Break it" step |
| --- | --- | --- |
| URL shortener | short codes never collide; redirects stay fast | 2 writers create the same code |
| Rate limiter | never more than N requests per user per window | a burst against a naive counter |
| WhatsApp / chat | no message lost; order kept per chat | reconnect mid-send |
| News feed | a new post reaches followers fast | fan-out for one celebrity |
| Dropbox | two editors never silently overwrite each other | concurrent upload of one file |
| Uber | one driver never gets two riders | 2 matches race for 1 driver |

## 6. Keep the template better

Learned something in a topic that every lab needs (a fix, a script, a rule)? Add it to this
template repo too, in a small PR.
