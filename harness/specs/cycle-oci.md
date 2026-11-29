# Cycle-as-OCI-Image Specification (`loyly.cycle-oci.v1`)

## 1. Purpose

In Löyly, `docs/` and `harness/` are source of truth while `impl/` is a disposable
build product. Committing generated code or bulky Allure/Playwright evidence into
git bloats repository history and blurs the boundary between specification and
build product.

Instead, a completed, scored cycle MAY be packaged as a single **immutable,
content-addressed OCI image** (`<registry>/<repo>:cycle-<CC>`) while committing
only three lightweight JSON files in git under `harness/cycles/<CC>/`:

- `checklist.json` — approved derived checklist
- `scores.json` — immutable legacy score record
- `oci.json` — digest-bound receipt (`loyly.cycle-oci.v1`) linking git to the OCI image

## 2. Conventions (Convention over Intelligence)

Every Löyly cycle OCI image follows four fixed conventions:

| Convention | Rule |
| --- | --- |
| **Base image** | Digest-pinned OCI base (`<ref>@sha256:<64-hex>`). Unpinned mutable tags (e.g. `:latest`, `:22-alpine` without `@sha256:...`) are refused. |
| **Runnable app (`/app`)** | Exact sealed `impl/` tree copied to `/app/`, owned by a non-root user, launched via `/app/start.sh 8901`. Runtime data writes outside `/app` and `/cycle` (e.g. `LOYLY_DATA_FILE=/tmp/loyly-data.json`). |
| **Audit bundle (`/cycle`)** | Immutable raw source evidence copied to `/cycle/`: `approved-contract.json`, `checklist.json`, `scores.json`, `final-verdicts.json`, `blind-packet/`, `blind-review.json`, `blind-probe/`, `panel-assessment.json`, `allure-results/`. Derived `allure-report/` HTML/JS bundles MUST NOT be packaged (regenerate on demand via `allure generate`). |
| **Non-root execution** | Container runs as a non-root `USER` (e.g. `node` or numeric `uid:gid`) and answers `GET /` cleanly under `--network none --cap-drop ALL --init`. |

## 3. Required OCI Labels

Every packaged cycle image MUST carry these OCI / Löyly annotations:

| Label | Meaning |
| --- | --- |
| `org.opencontainers.image.source` | Canonical repository URL |
| `org.opencontainers.image.revision` | Exact 40-hex `source_commit` |
| `io.loyly.cycle` | Two-digit cycle identifier (`<CC>`) |
| `io.loyly.slice` | Slice / scope identifier (e.g. `01-booking-core`) |
| `io.loyly.score` | Filed score ratio (`<passed>/<total>`) |
| `io.loyly.panel-outcome` | Post-score panel outcome (`ready-for-review`, `not-ready`, or `skipped`) |
| `io.loyly.candidate-sha256` | Exact 64-hex tree digest of `impl/` |
| `io.loyly.checklist-sha256` | Exact 64-hex digest of `harness/cycles/<CC>/checklist.json` |
| `io.loyly.scores-sha256` | Exact 64-hex digest of `harness/cycles/<CC>/scores.json` |

## 4. Receipt Contract (`loyly.cycle-oci.v1`)

Filed at `harness/cycles/<CC>/oci.json`:

```json
{
  "schema": "loyly.cycle-oci.v1",
  "cycle": "02",
  "slice": "01-booking-core",
  "image": "ghcr.io/ragavsathish/loyly:cycle-02",
  "image_id": "sha256:<64-hex>",
  "image_digest": "sha256:<64-hex>",
  "image_size_bytes": 251807810,
  "oci_archive_sha256": "<64-hex>",
  "source_commit": "<40-hex>",
  "candidate_sha256": "<64-hex>",
  "checklist_sha256": "<64-hex>",
  "scores_sha256": "<64-hex>",
  "score": "11/11",
  "panel_outcome": "not-ready",
  "pushed": false,
  "push_status": "Built and verified locally; registry credentials not configured."
}
```

## 4b. OCI 1.1 Provenance Referrer Layout (`loyly.cycle-provenance.v1`)

To preserve full Pi durable audit & session provenance without bloating or
exposing raw conversation transcripts inside the runnable `:cycle-<CC>`
container image, `bin/loyly-clj cycle-oci attach-provenance <spec.json>`
emits a standard **OCI 1.1 Image Layout** (`oci-layout` + `index.json` +
`blobs/sha256/<hex>`) containing an artifact referrer manifest pointing at
`subject: <cycle-image-digest>` (`artifactType: application/vnd.loyly.pi-provenance.v1`):

| Layer Media Type | Title | Purpose |
| --- | --- | --- |
| `application/vnd.loyly.cycle-provenance.v1+json` | `provenance.json` | Binds `subject`, `source_commit`, `candidate_sha256`, `checklist_sha256`, `scores_sha256`, `score`, `panel_outcome`, models, and SQLite blob digests |
| `application/vnd.loyly.pi-cycle-audit.v1+sqlite3` | `cycle-audit.sqlite` | `VACUUM INTO` single-file snapshot of `cycle.PROTOTYPE.sqlite` via `pod-babashka-go-sqlite3` (`node:sqlite` fallback), verified via `PRAGMA integrity_check = ok` and SQLite3 magic header |
| `application/vnd.loyly.pi-session-lineage.v1+sqlite3` | `session-lineage.sqlite` | Optional `VACUUM INTO` snapshot of `builder-lineage/session.sqlite` (secret-scanned via `gitleaks` + regex fallback; refused if raw credential patterns are detected) |

When `update_receipt: true` is set, `provenance_manifest_digest` and
`pi_audit_sqlite_sha256` (and optional `pi_session_sqlite_sha256`) are recorded
in `harness/cycles/<CC>/oci.json` without modifying `scores.json`. Verify any
layout offline with `bin/loyly-clj cycle-oci verify-provenance <layout-dir>`.

## 4c. OCI 1.1 Infra-State Referrer Layout & `oras` / `gitleaks` Integration

Deployment state (`pulumi`, `terraform`, `kubernetes-sqlite`, `kubernetes-etcd`,
or `aws-cdk`) MAY also be sealed into the same OCI 1.1 Image Layout as a
separate referrer (`artifactType: application/vnd.loyly.infra-state.v1`) via
`bin/loyly-clj cycle-oci attach-infra-state <spec.json>` (or automatically in
one step during `bin/loyly-clj cycle-oci deploy up`), verified offline via
`verify-infra-state <layout-dir>` and bound into `oci.json`
(`infra_state_manifest_digest`, `infra_state_sha256`).

- **Secret scanning (`gitleaks`):** `bin/loyly-clj cycle-oci scan-secrets <file>`
  scans transcripts, infra state, and provenance layers with `gitleaks` (150+
  provider token rules) alongside the structural JSON secret key redactor.
- **Standard OCI 1.1 registry operations (`oras`):**
  `bin/loyly-clj cycle-oci discover <layout-or-ref>`, `oras-attach`, and
  `push-referrers` interoperate directly with standard OCI 1.1 registries via
  `oras`.

## 5. Non-Negotiable Invariants

1. **Post-score only:** Packaging MUST refuse if `checklist.json` or `scores.json` is missing or if `candidate_sha256`, `checklist_sha256`, or `scores_sha256` differs from the filed/sealed bytes.
2. **Score immutability (`C4`):** Building, verifying, or pushing a cycle OCI image MUST NOT modify `harness/cycles/<CC>/scores.json`.
3. **Digest-pinned base & non-root user:** Unpinned base images and `root` runtime users are refused.
4. **Honest push attestation:** `pushed: true` MUST be refused unless a valid 64-hex `image_digest` (`sha256:<64-hex>`) from the registry is recorded. When credentials/scopes are absent, `pushed` MUST remain `false`.
5. **Raw source evidence only:** `/cycle/` MUST carry `allure-results/` (raw JSON + attachments) and MUST refuse derived `allure-report/` bundles.
6. **No secrets or host leakage:** Host scratch paths, environment secrets, and registry tokens MUST NOT be baked into the image, labels, provenance SQLite layers, or `oci.json`.
7. **Archive ≠ acceptance:** Pushing a cycle OCI image preserves a runnable, auditable artifact; it does NOT promote `impl/` into git or override a `not-ready` panel outcome. Promotion still requires a passing gate, reviewed evidence, filed score, and explicit operator acceptance.

## 6. 6-Phase Lifecycle & Tiered Evidence Principle

A Löyly trial follows six phases modeled on a pre-registered scientific
experiment:

```text
prepare  →  build  →  grade  →  seal  →  ratify  →  audit
```

First-cycle **`ratify`** MUST focus on minimal **Verification & Validation**
evidence proving the program solves the user need and meets the spec — without
piling unrelated non-functional or harness self-checks into initial ratification:

| Tier / Profile | Exact Allure Schema Techniques | Phase |
| --- | --- | --- |
| **Instrument (`instrument`)** | `formal-verification`, `lint`, `type-check`, `regression` | `prepare` (calibrates harness, separate from product evidence) |
| **Ratification Core (`vv-minimal`, default)** | `unit`, `acceptance`, `usability`, `ui-ux`, `smoke`, `audit-trail` | `build → grade → seal → ratify` |
| **Hardening (`hardening`)** | `coverage`, `mutation`, `property-based`, `fuzz`, `api-spec`, `http-record-replay`, `restore-verification`, `recovery-verification`, `chaos`, `logs` | `audit` (layered directly against sealed `:cycle-NN`, `--read-only --tmpfs /tmp`) |
| **Operations & NFR (`ops`)** | `service-latency`, `benchmark`, `load`, `performance`, `profiling`, `metrics`, `workload-health`, `network-connectivity`, `network-isolation`, `runtime-file-activity`, `runtime-process-activity`, `configuration`, `tap-compare`, `promotion-analysis` | `audit` (layered directly against sealed `:cycle-NN` before promotion) |

All measurement identifiers preserve exact `lifecycle` (`pre-production`,
`deploy`, `release`, `post-release`) and `technique` names from
`harness/pi-durable/allure-lifecycle-result.schema.json`. Post-ratification
`audit` assays and read-only `auditor` peer review target the sealed OCI image
directly without modifying `scores.json`.

## 7. Executable Spec & Implementation

- Executable Gherkin scenarios: `harness/specs/cycle.spec.feature` (`@cycle-020`, `@cycle-021`, `@cycle-022`)
- Pure `.cljc` contract, OCI 1.1 referrer & Dockerfile planner: `harness/loyly-clj/src/loyly/cycle_oci.cljc`
- Unified Allure 3 emitter, packing, quality gate & renderer: `harness/loyly-clj/src/loyly/allure.cljc` + `harness/pi-durable/cljs/{allurerc,loyly-allure-plugin}.cljs`
- Tiered Allure lifecycle measurement CLI & `.cljs` container probes: `harness/loyly-clj/src/loyly/measure_allure.cljc`, `measure_extended.cljc`, `loyly.probes.{common,pre-build,oci}`
- Recorded receipts: `harness/cycles/02/oci.json` through `harness/cycles/09/oci.json`

