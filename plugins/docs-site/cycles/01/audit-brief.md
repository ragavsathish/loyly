# Findings Brief — docs-site Cycle 01 (post-score, read-only audit)

Auditor: `claude-sonnet-5-5-high` · Pinned commit `f6e562044884e957782d44e0b073a86a3fa8cf0b` · Filed score **15/15** · Panel `ready-for-review`
Sealed artifacts were not modified. This file is the only write.

## 1. Digest & Invariant Cross-Check

| Invariant | Result | Receipts agreeing |
|---|---|---|
| `source_commit` (40 hex) | `f6e56204…8cf0b` ✅ | approved-contract (also `controller_commit`), checklist, scores, oci.json, provenance-spec, provenance.json + manifest annotation |
| `candidate_sha256` | `866dc1c4…930c93` ✅ | candidate-freeze, scores, code-health, panel-assessment, oci.json, provenance-spec, provenance.json + annotation, final-verdicts |
| `checklist_sha256` | `07eb5116…96f8` ✅ recomputed by `shasum -a 256` | panel-assessment, oci.json, provenance-spec, provenance.json + annotation |
| `scores_sha256` | `28588316…8fb6` ✅ recomputed | panel-assessment, oci.json, provenance-spec, provenance.json + annotation |
| C4 score immutability | ✅ `scores.json` and `checklist.json` hash to the values sealed in the panel, OCI and provenance receipts. Panel has `original_score_unchanged: true`. |
| `provenance_manifest_digest` | `sha256:2bbb2cf6…0480` ✅ file hash of the blob equals the digest in `provenance-layout/index.json` and `oci.json` |
| Provenance referrer | ✅ OCI 1.1 manifest, `artifactType application/vnd.loyly.pi-provenance.v1`, `subject` = cycle image `sha256:96a81bfe…` (matches `oci.json` `image_id` and size 242930855). 3 layers: `provenance.json`, `cycle-audit.sqlite`, `session-lineage.sqlite`. See note A. |
| Archive digests | ✅ `cycle-01.oci.tar` = `6986a7f2…`; `evidence-01.oci.tar` = `73ba211a…` (both match `oci.json`) |
| Raw Allure | ✅ 19 `*-result.json` files (15 scenarios + other checks + blind-usability result); **no** `allure-report/` directory |
| Code health | ✅ `loyly.code-health.v1`, 18/18 files ≥ floor 10. It covers 18 of the 20 frozen files; `assets/site.css` and `start.sh` are not scored. |
| OCI scans | `cycle-01.oci.tar` **CLEAN** (0 findings; 9 layers, 80 files) · `provenance-layout` **CLEAN** (0 findings) · `evidence-01.oci.tar` **NOT CLEAN** (2 blocking at `fail_on: MEDIUM`; see OCI-BASE-01) |

Notes:
- **A.** `provenance.json` has no literal `has_session_lineage` key. Session lineage is proven by the `session-lineage` entry in `sqlite_artifacts` and the third layer. `provenance-spec.json` has `update_receipt: false`. The `provenance-layout/blobs` directory also holds stray `…-wal` and `…-shm` SQLite sidecar files that are not referenced by any manifest. They are harmless, but the layout is not strictly minimal.
- **B.** `scores.json` item 002 says "25 files on disk, 23 manifest-indexed". This is consistent with the plan (23 indexed) but is wording to tighten.

## 2. Independent Findings & Anomalies

- **GATE-BUG-01 (instrument, medium).** Stock `impl/gate_checks/advanced.clj` (check-015) needs the literal `removeAttribute('src')`. The candidate emits `removeAttribute("src")`, which is functionally identical (20/20 real-Chrome lightbox close checks, Escape and Close). **The stock gate scores 14/15. The filed 15/15 comes from behavioural grading plus a quote-agnostic needle in a `/tmp` copy.** The score is defensible. But the repo's own gate does not reproduce it, and the fix has not landed in the instrument.
- **ORACLE-NOTE-01 (instrument, low).** `oracle/driver.clj --bundle` runs the incumbent `impl/generate.clj` for case-09 run-2. An unswapped repo therefore gives 9/10. The 10/10 holds only with the candidate `impl/` swapped into a temp repo copy. It is disclosed in `panel-assessment.json`. It is a lane-selection quirk, not a candidate defect.
- **OCI-BASE-01 (supply chain, medium-high, blocks push).** `evidence-01.oci.tar` has 2 findings, both from the upstream `babashka/babashka` Debian base: HIGH `suspicious-secret-filename` on `usr/lib/ssl/cert.pem` (the system CA bundle) and MEDIUM `host-home-path-leak` (`/home/buildd/` in the config history, from the base image build). Neither comes from loyly content, and both are probably false positives. But `oci.json` records `push_status` as "deep-scanned locally" and does not mention that the evidence image fails the gate. `cycle-01.oci.tar` and `provenance-layout` are CLEAN, so the evidence-image alerts do not touch the scored or provenance artifacts. `pushed: false` is the correct state.
- **BLIND-UX-01 (usability, verdict `usable`, 10 friction notes).** Main points:
  1. The jargon (Weismann, Germline, OCI 1.1, Allium 3, DTCG, Allure 3, g_i, δ_t) comes before any plain "what does this do for me" line.
  2. Small desktop diagram text, a clipped "UX Affordances Organ" pill, and a caption struck through by the dashed loop line.
  3. On mobile, about 2.5 of 5 organism stages are visible, and the "Plugins" tab is clipped with no scroll hint.
  4. The Cycles page shows "Score 23/23" beside "Panel Outcome: not-ready" for gen 11 with no explanation.
  5. Method says "INV-1 through INV-N", which reads as a placeholder, and several guides link out to GitHub.
  6. The "Philosophy" tab has no matching heading, and the home page has no call to action pointing to Adopt.
  7. A literal `[DIAGRAM SVG]` placeholder appears in the text dump, so alt text is unconfirmed.
  8. The refusal names 9 paths but has no restore hint and no count for the 4 globs and directories.

  Blind review was static (two screenshots plus text truncated to about 1,500 characters per page). It did not cover dark theme, tablet, keyboard, the lightbox or the replay. Those are covered only by Playwright, not by a human-like review.

## 3. Optional Draft Decision D14 (for the operator; not applied)

> **D14 — Instrument and evidence hygiene before Cycle 02.** Pruned branches: (a) leave the stock gate as is and rely on per-cycle `/tmp` patches; (b) push `evidence-01` as is.
> 1. Make check-015 quote-agnostic (`removeAttribute\(['"]src['"]\)`), or require behavioural evidence. Re-run the stock gate and expect 15/15.
> 2. Make `oracle/driver.clj` case-09 use the same lane as the candidate under test (or fail on an unswapped `--bundle`) instead of a footnote.
> 3. Pin or allow-list the known false positives for the `babashka` base (`usr/lib/ssl/cert.pem`, `/home/buildd/`) with the base digest recorded. Or move the evidence image to a base that scans clean. Do not push `evidence-01` until `oci-scan-evidence` is clean or the allow-list is ratified.
> 4. Record the 18-of-20 code-health scope (`site.css` and `start.sh`) in the contract, and drop the stray `-wal`/`-shm` sidecar blobs from `provenance-layout`.
> 5. Carry the BLIND-UX-01 items 1, 4, 5 and 6 into the Level 1 spec as backlog, so they become spec requirements rather than ad-hoc fixes.

## 4. Operator Recommendation: **ACCEPT** (Cycle 01 score and provenance); do **not** push `evidence-01`

Rationale:
- Every cross-receipt invariant holds: commit, candidate digest, checklist and scores digests, the provenance manifest digest and C4 immutability. The OCI 1.1 provenance referrer is correctly bound to the scored image, and the scored image and provenance layout scan clean.
- The 15/15 score is backed by behavioural evidence. It is not backed by the stock gate, which gives 14/15 because of GATE-BUG-01. That is an instrument defect, not a candidate regression, and it was disclosed openly.
- OCI-BASE-01 and the blind-UX notes are not scoring defects. The first is a push blocker and the second is spec backlog. A LOOP is not warranted. D14 is the better place to close them.
- This is a recommendation only. The human operator ratifies, accepts, and approves any registry push.
