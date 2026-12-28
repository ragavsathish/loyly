# Plugin: Bayesian Posterior (Scicloj `cmdstan-clj` / Stan NUTS)

Optional Löyly plugin for hierarchical Bayesian plate modeling (`μ → α_c → β_k → ν_i`) across multi-cycle `scores.json` histories using **Scicloj [`cmdstan-clj`](https://github.com/scicloj/cmdstan-clj)** (Stan NUTS/HMC) and **Scicloj Noj** (`tablecloth`, `tableplot`, `clay`).

- **Not required for Core Löyly:** Single-cycle and small-suite teams can read `scoreboard.clj` directly without Bayesian calibration.
- **Declarative Stan Model:** [`stan/loyly_posterior.stan`](stan/loyly_posterior.stan) (non-centered C4 plates, marginalized spec-gap $g_i$, Dawid-Skene $s > f$ with judge golden anchors, deduplicated Allure tool reporters, deterministic anchors, conjugate oracle $\omega$, and in-model PPC `generated quantities`).
- **Prerequisite:** Install [CmdStan](https://mc-stan.org/docs/cmdstan-guide/installation.html) and set `STAN_HOME=/path/to/cmdstan`, or build [`Dockerfile`](Dockerfile).
- **CLI Entrypoint:** `plugins/bayesian-posterior/bin/loyly-posterior --cycles-dir <dir> [--model <model.json>] [--html <out.html>] [--sbc] [--json]`
- **Specs:** `@cycle-024`, `@cycle-025`, `@cycle-026`, `@loyly-cycle-004`
