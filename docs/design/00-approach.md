# 00: Approach

## The framework

```
Requirements --> Core entities --> API --> High-level design --> Deep dives
 (what, top 3)    (the nouns)     (contract)  (one FR at a time)    (driven by NFRs)
```

Rules:

- **Top 3 functional requirements only.** Everything else is written down as *below the line*
  so we know we chose not to build it.
- **Functional requirements first, then non-functional ones.** Get a simple design that works,
  then let the non-functional requirements (consistency, scale, latency) point at what breaks.
- **Start with a simple API and evolve it.**
- **Deep dives compare options.** For each problem, a bad, a good and a great option. In this
  lab we **run** the options and compare numbers.
- **Don't follow rules blindly.** Say why when we deviate from the source design.

## How the lab steps map onto the framework

TODO(topic): fill in at step 1.

| Lab step | Framework stage | Design doc |
| --- | --- | --- |
| 1. The problem, on paper | Requirements, entities, API | 01, 02, 03 |
| 2. The naive app | High-level design, simplest version | 04 |
| 3. Break it | Shows why a non-functional requirement needs work | 05 section 1 |
| 4. Fix it two or three ways | Deep dive on the invariant | 05 section 1 |
| 5+. ... | Deep dives, one per non-functional requirement | 05 |
