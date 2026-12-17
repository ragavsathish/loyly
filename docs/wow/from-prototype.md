# From prototype: the prototype as the oracle

> Extends [`way-of-working.md` §5](way-of-working.md#5-regeneration-as-a-validation-instrument).
> There, the vibe run is mined for knowledge and compared with the
> regenerated app once, at the end. Here, the prototype keeps running beside
> the rebuild, and every slice is checked against it before it is accepted.

Most real projects do not start from interviews. They start from something
that already runs: a vibe-coded prototype, a Claude-built demo, an internal
script that grew. That running thing is the best evidence of current
behaviour there is, and also full of rules nobody chose (INV-1). This page
says how to use it as evidence without letting it become the spec.

The prototype is **evidence, not authority**. What it does is recorded in
`raw/`; what the product should do is decided in `docs/wiki/` and
`docs/plan/`. Where the two differ, the difference is a decision
(`decisions.md`), never a silent copy.

---

## 1. Run the prototype as an oracle

For each slice, write a small, read-only driver that calls the prototype's
own code on a fixed set of **neutral cases** and stores what comes back as a
**reference** (exact outputs) and a **golden** (the subset the slice
promises). Neutral means the cases are written in the slice's terms, not the
prototype's: a lane-agnostic verifier compares references and goldens with
whatever the rebuild produces, through a thin per-lane adapter that only
maps formats.

- The driver never edits the prototype. It imports or runs it as it is, with
  bytecode and caches switched off, from a pinned commit.
- Cases cover the slice's rules, its refusals, and its edge cases. A case
  that only exists to exercise a prototype quirk is labelled as such.
- The verifier reports per case: identical, different (with the field), or
  refused by one side only.

## 2. Trust the oracle only after it reproduces stored runs

Before an oracle judges any rebuild, it must reproduce the prototype's own
**stored runs** exactly: run manifests, saved outputs, reports. If the
prototype was ever run for real, those runs are the ground truth for the
oracle itself.

- Feed the oracle the stored run's inputs; compare with the stored outputs.
- Every mismatch is a fact about the prototype (hidden state, ordering, a
  cap applied elsewhere, a version drift) and goes to `raw/` before anything
  else.
- Normalise only what is provably random (timestamps, generated ids,
  elapsed times, absolute paths), and list each normalised key.

An oracle that has not reproduced a stored run is a guess, and its verdicts
are not filed.

## 3. Findings go into the spec before the build

The order matters. Run the oracle **before** the builder ever sees the slice.

1. Record each oracle finding as a raw note (`raw/run/oracle-<slice>.md`)
   with exact source locators, and add it to `raw/SHA256SUMS` as an
   addendum. `raw/` stays immutable.
2. Carry every finding into the spec layers: the wiki page (footnoted to the
   raw note), the slice plan's rules and I/O contract, `spec.feature`
   scenarios, any formal model of the slice, and `decisions.md` when the
   product keeps, drops or changes a prototype behaviour.
3. Only then cut the room and build.

Builder gaps (a `SPEC-GAP` the builder had to guess around) are findings
too: they go back through the same path, and the slice is **rebuilt** from
the fixed spec. The rebuild passing the oracle is the proof that the spec,
not the previous build, carries the fix.

"Spec is the asset, never miss the findings": a finding that lives only in a
chat, a cycle log or a builder's notes is lost at the next regeneration.

## 4. Replay recorded AI replies

Slices that call a model cannot be compared live: the model answers
differently each time. Compare them by **replay**:

- From the prototype's stored runs, extract every model reply and tool call
  (session event logs, transcripts) in the order they happened.
- Feed the same replies into the prototype's own code path with a stub
  runner, and confirm it reproduces the stored results. This is step 2 for
  AI slices.
- Feed the same replies into the rebuild through the same stub contract and
  compare.

Replay tests everything around the model: prompt assembly, parsing, retries,
caps, persistence. It does not test the model, and the page says so where a
slice's verdict is reported.

## 5. Evidence images, separate from cycle images

Package each slice's oracle as its own OCI image: driver, cases, references,
goldens, verifier and a self-check, on a base pinned by digest, with labels
naming the prototype commit and slice. Keep it apart from the cycle's `/app`
image ([`harness.md`](harness.md), cycle-OCI). The cycle image says what was
built; the evidence image says what it was judged against, and it can judge
any later lane without change.

Verify each blob hash after export, and record the index digest in the cycle
record so a verdict always names the exact oracle that produced it.

## 6. The cycle, end to end

```
prototype (pinned, read-only)
   │  stored runs ──► oracle must reproduce them  (§2)
   ▼
oracle cases + goldens  ──►  findings ──► raw/ ──► wiki, plan, spec, model  (§3)
   │                                                       │
   │                                                       ▼
   │                                      fenced room ──► build ──► gate ──► grade
   │                                                       │
   └──────────────── verify rebuild against goldens ◄──────┘
                         │
                 gap? ──► spec fix ──► rebuild   (§3)
```

A slice is done when the grader passes it, the gate is clean, and the
oracle reports every case identical or explained by a recorded decision.

---

## Appendix A: Stack lanes

When the rebuild targets a different stack from the prototype, each stack
is a **lane**, and the lane carries its own rules outside the spec (INV-2):

- A pinned toolchain with a checksum list and a vulnerability scan of every
  dependency, kept in the lane's brief, never in `docs/wiki` or `docs/plan`.
- Library choice: prefer the stack's idiomatic wrapper over raw host-platform
  calls; where none exists, isolate each raw call and list it in the build's
  README.
- Lint and format gates run in the gate step, beside the tests.
- Module names come from the architecture map, not from the builder.
- Bad input is refused cleanly, at the boundary, with the spec's messages.

The lane's adapter to the oracle (§1) is the only lane-specific part of the
evidence; the cases, goldens and verifier are shared by every lane.

## Appendix B: Worked example

A code-discovery tool, vibe-built in one language, rebuilt slice by slice in
another lane:

| Slice | Oracle | Stored-run check | Findings into spec | Result |
|---|---|---|---|---|
| Pattern syntax | 29 neutral cases | n/a (pure function) | 2 rules, 1 model bug found by the builder | 29/29, grader 16/16 |
| Name selection (AI) | 40 cases, parse rule and cap transcribed | cap and parse rule located in prototype source | 7 rules, 4 builder gaps, rebuild | 40/40, grader 14/14 |
| Flow grouping | 22 cases, seeded | clustering score 0.78 recorded | 3 decisions | 22/22, grader 13/13 |
| Flow saving (AI) | replay of every recorded save | 18 of 18 identical | pending | pending |
| Requirement links | deterministic, exact | 14 of 14 stored links reproduced | 6 rules; one behaviour now stops the build | pending |
