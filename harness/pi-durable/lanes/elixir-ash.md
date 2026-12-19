# Stack Lane: Elixir 1.18 + Ash 3 (`elixir-ash`)

> Lives strictly outside `docs/wiki/` and `docs/plan/` (INV-2 / `docs/wow/from-prototype.md`
> Appendix A). Pair this lane brief with `harness/pi-durable/builder-instruction.md` and
> `harness/pi-durable/Dockerfile.builder-elixir-ash` when running a clean-room cycle on the
> Elixir + Ash stack.

## 1. Pinned Toolchain & Offline Cache

- **Base image:** `elixir@sha256:5d8f45b9a72d0eb9d5ba023a38c1de8660e1cbba02557b8b0f959078130b39c6` (`elixir:1.18-otp-27-alpine`)
- **Builder image:** `loyly-builder-elixir-ash:latest` built from `harness/pi-durable/Dockerfile.builder-elixir-ash`
- **Pre-warmed offline Hex cache:** `/opt/elixir-cache` (`deps/`, `mix.lock`, `_build/{test,prod}`, `MIX_HOME=/opt/mix`, `HEX_HOME=/opt/hex`, `HEX_OFFLINE=true`).
- **Keep `impl/` cache-free:** Never commit or leave `_build/` or `deps/` inside `impl/`. Under `--network none --read-only --tmpfs /tmp:exec`, seed `/tmp/loyly-elixir-build` from the pre-compiled cache once per env and compile with `MIX_BUILD_ROOT=/tmp/loyly-elixir-build`:
  ```sh
  mkdir -p /tmp/loyly-elixir-build
  [ -d "/tmp/loyly-elixir-build/$MIX_ENV" ] || cp -R "/opt/elixir-cache/_build/$MIX_ENV" "/tmp/loyly-elixir-build/$MIX_ENV"
  cp -f /opt/elixir-cache/mix.lock /tmp/loyly-elixir-build/mix.lock
  ```
  In `impl/mix.exs`, point `deps_path: "/opt/elixir-cache/deps"` and `lockfile: "/tmp/loyly-elixir-build/mix.lock"` when `/opt/elixir-cache/deps` exists, and invoke Mix with `MIX_BUILD_ROOT=/tmp/loyly-elixir-build` and `--no-deps-check`.

## 2. Target Architecture & Idiomatic Libraries

| Concern | Idiomatic Elixir + Ash Choice |
| --- | --- |
| **Domain & resources** | `Ash.Domain` + `Ash.Resource` with declarative attributes, actions, identities, policies (`Ash.Policy.Authorizer`), and named validation/change modules (no anonymous inline `change fn` / `validate fn` closures) |
| **Lifecycles & state** | `AshStateMachine` for multi-state transitions (e.g., `HELD -> UNDER_NOTICE -> REASSIGNED`, occurrence `SCHEDULED -> RELEASED -> CLAIMED`) |
| **Persistence** | `AshSqlite.DataLayer` (`ecto_sqlite3`) writing to `LOYLY_DATA_FILE` (or `LOYLY_DATA`, defaulting to `/tmp/loyly-data.sqlite3`), WAL mode + serialized write transactions (`BEGIN IMMEDIATE` / GenServer write gate) so 100 overlapping in-flight HTTP races guarantee exactly one winner (`@item-01-010`, `@item-02-012`) |
| **HTTP & Web UI** | `Bandit` + `Plug.Router` (or `AshJsonApi.Router` mounted alongside server-rendered HTML views) — zero external JS frameworks required; accepts both `application/json` and `application/x-www-form-urlencoded` |
| **Design tokens & UX** | Bundle `docs/plan/tokens.json` verbatim into `impl/priv/tokens.json` (read via `Application.app_dir` / `:code.priv_dir` — never via `../../docs/plan/tokens.json`), serve inline SVG favicon + `GET /favicon.ico`, wrap wide tables in `.table-wrap` so `390×844` has zero horizontal overflow |
| **Observability** | Structured JSON stdout request log (`ts`, `method`, `path`, `status`, `duration_ms`, `traceId`), `GET /healthz`, `405` + `Allow`, W3C `traceparent` propagation + `x-trace-id`/`x-span-id` response headers, and `LOYLY_OTEL_LOG` JSONL span append |
| **Testing & properties** | `ExUnit` (real HTTP tests via `:httpc` against a booted Bandit listener naming every `@item-NN-SSS`) + `StreamData` property tests |

## 3. Mandatory Gate & Quality Checks (`impl/test.sh` & `impl/start.sh`)

Both scripts MUST be executable POSIX `#!/bin/sh` (`set -eu`, zero bashisms, cwd-independent via `pwd -P`):

1. **`impl/test.sh`** (untimed — runs compilation, static checks, and all tests):
   - Compiles with `mix compile --warnings-as-errors` (with `MIX_BUILD_ROOT=/tmp/loyly-elixir-build`).
   - Enforces formatting and static analysis:
     - `mix format --check-formatted`
     - `mix credo --strict`
   - Runs `mix test` driving every stamped `@item-NN-SSS` over live HTTP (including 100-run concurrency races and real OS-clock `DateTime.utc_now()` deadlines — no hidden clock-set endpoints).
   - Pre-compiles the `prod` target (`MIX_ENV=prod mix compile`) so `impl/start.sh` answers on poll 1–2 of 20.
2. **`impl/start.sh PORT`** (10-second boot budget):
   - Boots the pre-compiled app on `127.0.0.1:${1:-8901}` (or `0.0.0.0`) with `MIX_BUILD_ROOT=/tmp/loyly-elixir-build` and `LOYLY_DATA_FILE="${LOYLY_DATA_FILE:-/tmp/loyly-data.sqlite3}"`.
   - Must work cleanly under `--read-only --tmpfs /tmp --network none --cap-drop ALL` as a non-root user.
3. **CodeScene Code Health (`10.00 / 10.00`):**
   - Keep every `.ex` and `.exs` file small, flat, and cohesive (functions `< 40` lines, cyclomatic complexity `<= 5`, no complex conditionals or large assertion blocks) and verify every file hits **`10.00 / 10.00`** via `code_health_review`.

## 4. Boundary & Refusal Discipline

- Validate and refuse invalid inputs cleanly at the boundary (Ash validations / Plug boundary) with the spec's exact refusal messages and actionable offers (`role="alert"`).
- Keep all read models (`postedList`, `heaterSchedule`, `invoicingSignals`) derived from the single Ash booking record at read time (D5) — never duplicate mutable state across views.
- Document module layout, Ash resources, and any raw platform calls in `impl/README.md` (which cites `docs/plan/`, never the reverse).
