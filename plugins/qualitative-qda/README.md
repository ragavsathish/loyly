# Plugin: Qualitative Discovery, ICR Gate & REFI-QDA OCI Referrers

Optional Löyly plugin for dual-coder qualitative synthesis of discovery sessions, Cohen's kappa inter-coder reliability (ICR) gating with single-operator Rule 3 discipline, and attaching immutable REFI-QDA (`.qdpx`/`.qdc`) archives as OCI 1.1 referrers.

- **Not required for Core Löyly:** Standard `raw/` → `docs/wiki/` discovery requires no QDA packaging or OCI referrers.
- **Process Guide:** [`docs/wow/discovery.md`](../../docs/wow/discovery.md)
- **Modules:** [`harness/loyly-clj/src/loyly/evidence/qualitative.cljc`](../../harness/loyly-clj/src/loyly/evidence/qualitative.cljc), [`harness/loyly-clj/src/loyly/oci/study.cljc`](../../harness/loyly-clj/src/loyly/oci/study.cljc)
- **CLI Entrypoints:** `bin/loyly-clj cycle-oci attach-study|verify-study`
- **Specs:** `@cycle-031`, `@cycle-032`
