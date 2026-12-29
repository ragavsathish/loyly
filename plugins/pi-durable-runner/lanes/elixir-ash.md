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
   - Keep every `.ex`, `.exs`, and `priv/static/**/*.js` file across `{lib,test}/**/*.{ex,exs}` (including `test/support/*.ex`) small, flat, and cohesive (functions `< 40` lines, cyclomatic complexity `<= 5`, `<= 4` arguments per function, no complex conditionals or large assertion blocks) and verify every file hits **`10.00 / 10.00`** via `code_health_review`.

## 4. Boundary & Refusal Discipline

- Validate and refuse invalid inputs cleanly at the boundary (Ash validations / Plug boundary) with the spec's exact refusal messages and actionable offers (`role="alert"`).
- Keep all read models (`postedList`, `heaterSchedule`, `invoicingSignals`) derived from the single Ash booking record at read time (D5) — never duplicate mutable state across views.
- Document module layout, Ash resources, and any raw platform calls in `impl/README.md` (which cites `docs/plan/`, never the reverse).

## 5. Full-Product Persistence & API Profile (Slices 01–04)

For full-product builds covering Slices `01–04` (`01-booking-core`, `02-slot-lifecycle` including `D12`, `03-exceptional-bookings`, and `04-authority-and-disputes`), use the full idiomatic Elixir 1.18 + Ash 3 persistence and API stack — **all pre-compiled offline** in `loyly-builder-elixir-ash:latest` under `/opt/elixir-cache/_build/{test,prod}/lib`:

### Verified Pre-Warmed Offline Dependencies (`loyly-builder-elixir-ash:latest`)

Verified offline under `--network none --read-only --tmpfs /tmp:exec` (`Elixir 1.18.6` / `OTP 27`, `Exqlite` SQLite3 NIF tested):

- **Core & Domain:** `ash` (`3.42.1`), `ash_state_machine` (`0.3.1`), `simple_sat` (for `Ash.Policy.Authorizer`)
- **SQLite Persistence:** `ash_sqlite` (`0.3.1`), `ash_sql` (`0.9.2`), `ecto` (`3.15.0`), `ecto_sql` (`3.15.0`), `ecto_sqlite3` (`0.27.0`), `exqlite` (`0.44.0`, compiled native NIF)
- **API & Web:** `bandit` (`1.16.0`), `plug` (`1.20.6`), `jason` (`1.4.5`), `ash_json_api` (`1.8.0`), `open_api_spex` (`3.22.4`)
- **Quality & Properties:** `stream_data` (`1.4.0`), `credo` (`1.7.19`, `runtime: false`)

### First-Try `mix.exs` Pattern (Offline Cache Safe)

Declare only dependencies present in `/opt/elixir-cache/mix.lock` and point `deps_path` + `lockfile` at the pre-warmed cache when `/opt/elixir-cache/deps` exists:

```elixir
def project do
  cache_deps = "/opt/elixir-cache/deps"
  build_root = System.get_env("MIX_BUILD_ROOT", "/tmp/loyly-elixir-build")

  [
    app: :loyly_sauna,
    version: "0.1.0",
    elixir: "~> 1.18",
    start_permanent: Mix.env() == :prod,
    deps_path: if(File.dir?(cache_deps), do: cache_deps, else: "deps"),
    lockfile: if(File.dir?(cache_deps), do: Path.join(build_root, "mix.lock"), else: "mix.lock"),
    deps: deps()
  ]
end

defp deps do
  [
    {:ash, "~> 3.4"},
    {:ash_state_machine, "~> 0.2"},
    {:ash_sqlite, "~> 0.2"},
    {:ecto_sqlite3, "~> 0.17"},
    {:ash_json_api, "~> 1.4"},
    {:open_api_spex, "~> 3.21"},
    {:bandit, "~> 1.6"},
    {:plug, "~> 1.16"},
    {:jason, "~> 1.4"},
    {:simple_sat, "~> 0.1"},
    {:stream_data, "~> 1.1"},
    {:credo, "~> 1.7", runtime: false}
  ]
end
```

Always compile/test with `MIX_BUILD_ROOT=/tmp/loyly-elixir-build` and `--no-deps-check` after seeding `/tmp/loyly-elixir-build/$MIX_ENV` and `/tmp/loyly-elixir-build/mix.lock` from `/opt/elixir-cache`.

### `AshSqlite.Repo` + `LOYLY_DATA_FILE` Pattern (Durability & Race Safety)

Use `AshSqlite.DataLayer` (backed by `Ecto.Adapters.SQLite3` / `Exqlite`) for all persistent domain resources so every state transition survives process restarts with zero custom flat-file serialization:

```elixir
defmodule LoylySauna.Repo do
  use AshSqlite.Repo, otp_app: :loyly_sauna

  def init(_type, config) do
    db_path =
      System.get_env("LOYLY_DATA_FILE") ||
        System.get_env("LOYLY_DATA") ||
        "/tmp/loyly-data.sqlite3"

    File.mkdir_p!(Path.dirname(db_path))

    {:ok,
     Keyword.merge(config,
       database: db_path,
       pool_size: 1,
       journal_mode: :wal,
       busy_timeout: 5_000,
       foreign_keys: :on
     )}
  end
end
```

Key reliability rules for `AshSqlite` under `--read-only --tmpfs /tmp:exec`:

1. **Single-writer pool + serialized writes:** `pool_size: 1` with `journal_mode: :wal`, `busy_timeout: 5_000`, and `config :ash, :disable_async?, true` prevents `SQLITE_BUSY` across concurrent requests. Pair SQLite `UNIQUE` constraints with a lightweight `GenServer` / transaction write gate around check-then-act transitions so 100/100 overlapping races (`@item-01-010`, `@item-02-012`) confirm exactly one winner.
2. **Idempotent startup DDL:** Register `config :loyly_sauna, ecto_repos: [LoylySauna.Repo]` and run idempotent `CREATE TABLE IF NOT EXISTS ...` / `CREATE UNIQUE INDEX IF NOT EXISTS ...` bootstrap statements during `Application.start/2` right after `Repo` starts and before `Bandit` binds the port. Never wipe existing rows on boot: restarting `impl/start.sh` against the same `LOYLY_DATA_FILE` MUST preserve all houses, schedules, standing slots, occurrences, queues, notices, time classes, transfers, policy revisions, disputes, and enforcement events.
3. **Ash resources, state machines, and policies:**
   - Declare `data_layer: AshSqlite.DataLayer` with `sqlite do table "..."; repo LoylySauna.Repo end` on persistent resources.
   - Use `AshStateMachine` for multi-state lifecycles (standing slots `held -> under_notice -> reassigned | held`, occurrences `scheduled -> released -> taken | scheduled`, disputes `open -> under_review -> resolved`).
   - Use `Ash.Policy.Authorizer` (`authorizers: [Ash.Policy.Authorizer]`) to enforce actor roles (`resident`, `manager`, `caretaker`, `board`) and multi-house isolation (`house_id` scoping) cleanly inside the domain.
4. **API + HTML + OpenAPI surface:**
   - Serve every route and form declared in `docs/plan/01..04/affordances.yaml` through `Bandit` + `Plug.Router` (accepting both `application/json` and `application/x-www-form-urlencoded`, returning exact affordance refusal alerts and WebMCP tool attributes).
   - Optionally mount `AshJsonApi.Router` (with `open_api_spex` at `/api/open_api`) alongside the `Plug.Router` for machine-readable JSON:API + OpenAPI 3.0 introspection over the Ash domain resources.
   - **Level 2 Design Compiler Allure packaging:** pass `--allure-out <cycle-allure-results>` to `plugins/design-compiler/export-design-cut.bb` (or `plugins/docs-site/design-compiler/export-design-cut.bb`) to drop the 3 standard Allure 3 records (`api-spec`, `formal-verification`, `tracing`) and all `{uuid}-attachment.*` design-compiler outputs straight into `/cycle/allure-results/` inside the Cycle OCI image with zero custom schemas or OCI referrer types.
5. **Restart-durability & full quality gate in `impl/test.sh`:**
   - Include an automated restart-durability test in `mix test` that writes records across Slices `01–04` to a temp SQLite file, stops the `Repo`/application supervisor, restarts it against the exact same `LOYLY_DATA_FILE`, and asserts every persisted entity and derived view is intact.
   - Keep `mix compile --warnings-as-errors`, `mix format --check-formatted`, `mix credo --strict`, `StreamData` property tests, and CodeScene `10.00 / 10.00` green across all `.ex` and `.exs` modules.

## 6. Cycle 15 → Cycle 16 Engineering Checklist

Carry every concrete lesson from Cycle 15's independent audit straight into the clean-room build:

1. **Fail-closed actor extraction (`D9`):** Extract the acting role from `actor-role` / `role` / `x-actor-role` with `:resident` as the ONLY default — NEVER `:board`. Board-only governance handlers (`ConfigureHousePolicy`, `PublishRuleRevision`, `RecordComplianceAttestation`) MUST refuse missing, blank, or non-`board` roles with `403` (`BoardOnly`) both at the Plug boundary and via `Ash.Policy.Authorizer`.
2. **Clock-sweep parity before `/api/json`:** Run `ScarcityService.advance_notice_clocks!()` inside a Plug before forwarding to `AshJsonApi.Router` (`/api/json`), so JSON:API reads never return stale pre-lapse `standing-slots` or `scarcity-notices` state after wall-clock deadlines pass.
3. **Per-weekday `TimeClassRule` identity (`D8`):** Key `TimeClassRule` per `(house_id, dressing_room, class_name, weekday)` (or store an explicit per-weekday slot map) so saving `family` slots on Sunday preserves Saturday's distinct slot starts rather than overwriting them.
4. **Runtime, API & HTML hygiene:**
   - Export `RELEASE_DISTRIBUTION=none` inside `impl/start.sh` (in addition to `Dockerfile`) so multiple local OTP release instances never collide on a shared node name.
   - Call `put_resp_content_type("application/json")` (never `"application/json; charset=utf-8"`, which Plug duplicates into a second `charset`).
   - Filter dated `invoicing_signals` to `date=D` when `GET /api/schedule?date=D` is requested, emit transfer billing signals strictly when the house's transfer surcharge toggle is enabled, and include `emergency_event_id` on emergency-access invoicing signals.
   - Render saved per-house money-policy toggle summaries on `/money-policy` and frozen dispute `evidence_snapshot` details (e.g. `<details>`) on `/disputes`, and keep mobile (`390×844`) tables readable via `.table-wrap` without cramping the Ref column into a narrow 43px wrap.
5. **CodeScene `10.00 / 10.00` by construction (every `.ex`, `.exs`, and `.js` file):**
   - **Zero Complex Conditionals:** extract compound `and`/`or` expressions into small named predicate helpers or `with` clauses.
   - **Zero Code Duplication:** parameterize repeated HTML form cards across screens via a shared card-renderer helper and share query lookup helpers across services.
   - **Zero Large Methods:** keep every Elixir function and ExUnit `test` block `<= 45` LoC (one scenario per `test` block).
   - **Zero Bumpy Road in `priv/static/app.js`:** keep every JS helper flat with cyclomatic complexity `<= 6`.
   - **`<= 4` arguments per function:** pass option maps or keyword lists instead of 5+ positional arguments in helpers, telemetry loggers, and test builders.

## 7. Cycle 16 → Cycle 19 CSS, Gate & P1 Invariants Checklist

Carry forward the Cycle 16–18 mobile layout fixes, gate coverage rules, and all P1/P2 audit findings into clean-room builds:

1. **Mobile CSS grid & `<760px` stacked table-card hygiene (`390×844`):** Define multi-column form/card grids (such as `.grid-two`) with `minmax(0, 1fr)` tracks and `min-width: 0` on grid children (collapsing cleanly to a single column on narrow viewports) alongside `.table-wrap` (`overflow-x: auto`) wrappers on desktop/tablet. On narrow mobile viewports (`<760px`), render populated multi-column data tables as stacked key-value cards using `td[data-label]` (hiding `thead`, displaying `tr` as bordered cards and `td::before { content: attr(data-label); }`) so right-hand columns (`Window`, `Basis`, etc.) never clip visually and strict cell-edge checks (`rect.right <= viewport + 1`) pass with zero horizontal scrolling.
2. **CodeScene gate glob (`{lib,test}/**/*.{ex,exs}` + `priv/static/**/*.js`):** Score every Elixir source, support, and test module — explicitly including `test/support/*.ex` compiled via `elixirc_paths(:test)` — plus `priv/static/**/*.js`. Cap every helper (including test HTTP clients) at `<= 4` positional arguments (use an options map/keyword list such as `request(method, url, opts)`) so 100% of files hit **`10.00 / 10.00`**.
3. **Fail-closed tenure role (`04-004`, Slice 04 `D10`):** When a house configures permitted `allowed_roles`, `POST /api/standing-slots` MUST refuse missing, blank, or unpermitted `tenure-role` with `403` (`TenureNotPermitted`) — never treat an omitted tenure role as eligible.
4. **Staff/governance role guard on no-shows & emergency access (`03-008`, `03-010`, Slice 03 `D10`):** `POST /no-shows` and `POST /emergency-access` MUST require an explicit authorized staff or governance role (`caretaker`, `manager`, or `board`) and refuse `resident` or omitted/blank actor with `403` (`StaffOnly`), recording no event and emitting no invoicing signal on refusal.
5. **Refusal atomicity on non-first heat-saving cancellation (`03-006`, Slice 03 `D9`):** Verify first-in-sequence eligibility before writing or mutating any booking/occurrence row so a `409` (`NotFirstInSequence`) refusal leaves `postedList` (including held status and `bookingRef`), `heaterSchedule`, and `invoicingSignals` byte-identical to pre-request state.
6. **Dated derived-view consistency (`02-001`, `02-002`, `02-003`, Slice 02 `D13`):** On date-specific schedule queries (`GET /api/schedule?date=D`): (a) an unclaimed released occurrence MUST NOT appear as `held` or heated for the standing holder (`02-001`); (b) a claimed single-week occurrence MUST name the claiming household (`taker`) — not the standing holder — on BOTH dated `postedList` and dated `heaterSchedule` (`02-002`); and (c) `invoicingSignals` MUST include only charges applicable to `date=D`, never leaking standing-slot charges from other dates (`02-003`).
7. **Governance heater-attempt read-back (`04-010`):** Include persisted refused and permitted remote heater command attempts in house governance read endpoints (`GET /governance/houses/:house`, `GET /governance/houses/:house/effective?date=D`) and render them on `/governance` alongside `SFS-EN 60335-2-53` compliance status so black-box checks can verify durable compliance audit history directly on the domain governance surface.
