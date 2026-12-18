# Step NN: <title>

**Design link:** `docs/design/0X-....md` section ...
**Idea in one sentence:** ...

## What we built

- ...

## How to run it

Say for every command: which terminal (Terminal 1 = app, Terminal 2 = everything else),
which folder and branch, and what you should see. One command per code block, except a
command that reaches the app on the host from Docker (k6): give both variants in one block.

### 0. Once, before you start

(folder, `git checkout <branch>`, `java -version`, `docker compose up -d`)

### Part A: <what you will see>

**Terminal 1.** Start the app:

```bash
# command
```

**Terminal 2.**

1. <what this does>

```bash
# command
```

You should see `...`.

2. <load test: run the line for your machine>

```bash
# Mac
docker run --rm -i -e BASE_URL=http://host.docker.internal:8080 grafana/k6 run - < load/<script>.js
# Linux / Raspberry Pi
docker run --rm -i --network host grafana/k6 run - < load/<script>.js
```

### When you are done

### If something goes wrong

| You see | Why | Fix |
| --- | --- | --- |

## Numbers

| Variant | Buyers | Tickets | Sold | Rejected | p50 | p95 |
| --- | --- | --- | --- | --- | --- | --- |
| ... | | | | | | |

## Quiz (multiple choice)

### Q1. <question>

- A) ...
- B) ...
- C) ...
- D) ...

<details><summary>Answer</summary>

**X.** Why X is right, and why each wrong option is wrong.
</details>

(3 questions, same format.)

## What surprised us

...

## What to understand

1. ...
2. ...
3. ...
