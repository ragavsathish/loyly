# Plugin: Bayesian Posterior & Scicloj Noj Calibration

Optional Löyly plugin for hierarchical Bayesian plate modeling (`μ → α_c → β_k → ν_i`) across multi-cycle `scores.json` histories using **Scicloj Noj** (`fastmath`, `tablecloth`, `tableplot`, `clay`).

- **Not required for Core Löyly:** Single-cycle and small-suite teams can read `scoreboard.clj` directly without Bayesian calibration.
- **Scicloj Project:** [`scicloj/`](scicloj/deps.edn)
- **CLI Entrypoints:** `bin/loyly-clj posterior` (Babashka) and `bin/loyly-clj posterior-scicloj --cycles-dir <dir> [--html <out.html>]`
- **Specs:** `@cycle-024`, `@cycle-025`, `@cycle-026`, `@loyly-cycle-004`
