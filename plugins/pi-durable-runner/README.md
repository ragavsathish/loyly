# Pi & Gondolin extensions and probe assets

This directory holds the 5 TypeScript modules
(`pi-extension.ts`, `pi-builder-extension.ts`, `gondolin-vm.ts`,
`pi-docker-extension.ts`, and `codescene-tool.ts`), the 6 ClojureScript modules
under `cljs/` compiled with `squint-cljs` (`npm run build:squint`) into
standalone Node ES modules (`allurerc.mjs`, `loyly-allure-plugin.mjs`,
`panel-otel-instrumentation.mjs`, `docker-common.mjs`, `docker-vm.mjs`,
`docker-panel-run.mjs`), plus the pinned JSON Schemas, panel plans, Dockerfiles
(`Dockerfile.builder-clj`, `Dockerfile.panel-multistack`), and agent
instructions. All cycle logic, builder-host policy/prompt/receipt/steering
logic, contract verification, grading-room management, blind review, panel
compilation, specialist workers (`loyly.panel.*`), container probes
(`loyly.probes.*`), and scoring live in [`../loyly-clj/`](../loyly-clj/)
(`.cljc` primary core + thin `.cljs` Node adapters). The original `harness/`
scripts still perform the self-check, physical fence, checklist, gate, score
and scoreboard.

## Docker tool routing & specialist panel (alternative to Gondolin VM)

When `/dev/kvm` is unavailable (or Docker is preferred over QEMU/libkrun):

- **Durable builder/grader sessions (`bin/loyly-clj builder-host` & `bin/loyly-cycle --run`):**
  set `LOYLY_SANDBOX_BACKEND=docker` (or leave `auto`, which selects Docker on
  Linux hosts without `/dev/kvm` or when a pinned `<image>/manifest.json`
  specifies `oci.image` without Gondolin VM assets). `docker-vm.mjs` (compiled
  from `cljs/docker-vm.cljs`) resolves the container image in precedence order:
  `LOYLY_DOCKER_IMAGE` → `<GONDOLIN_GUEST_DIR>/manifest.json`
  (`config.oci.image` or `oci.image`) → `node:22-alpine`, with
  `LOYLY_DOCKER_NETWORK` (`none` when `ALLOWED_HOSTS` is empty, else `bridge`).
  `pi-builder-extension.ts` routes all tool calls via `docker-vm.mjs` +
  `@earendil-works/pi-env`.
- **Parallel specialist panel (`docker-panel-run.mjs`):** `loyly.panel-vm/run-panel-vms`
  defaults to `docker-panel-run.mjs` (compiled from `cljs/docker-panel-run.cljs`)
  when no `:gondolin-fn` override is injected and `LOYLY_SANDBOX_BACKEND` is
  `docker`/`auto`. Each specialist runs concurrently in its own
  `--network none`, `--cap-drop ALL`, `--security-opt no-new-privileges:true`
  container with read-only `/candidate` and `/worker` mounts, emitting a
  `Docker container execution receipt` (`isolation: "docker-container"`) and
  verifying `parallel_overlap_ms > 0`.
- **Interactive `pi` CLI:** keep `pi` and provider auth on the host while
  routing `read`, `write`, `edit`, `bash`, `grep`, `find`, `ls`, and `!`
  commands into a Docker container:
  ```sh
  pi -e harness/pi-durable/pi-docker-extension.ts --docker-image node:22-alpine --docker-network none
  ```
- **Clock-advancement deadline scenarios (`02-008`..`02-010`):** hardened
  `--cap-drop ALL` Docker containers drop `CAP_SYS_TIME` by default, so
  `date -u -s` inside a default Docker grader container returns
  `Operation not permitted` (and an honest grader files those items as
  `not reached:`). On time-namespaced/isolated Docker runtimes where container
  clocks do not mutate the host clock, opt in via
  `LOYLY_GUEST_USER=root LOYLY_DOCKER_CAP_ADD=SYS_TIME`; otherwise use a
  Gondolin QEMU VM on a KVM/Apple Silicon host for full guest clock control.

## Run a pinned live cycle

Install dependencies in `harness/loyly-clj` and `harness/pi-durable`. Set
`JAVA_HOME` to Java 21 when required by the contract. Create an ignored JSON
contract matching [`live-run.schema.json`](live-run.schema.json), then run from
the repository root:

```sh
bin/loyly-cycle --check scratch-production-cycle-XX/live-run.json
bin/loyly-cycle --run scratch-production-cycle-XX/live-run.json
```

The contract pins the clean controller and source commits, selected specs and
checklist, agent wrappers and instructions, model names (builder and grader
must differ), Allure schema, panel plan, and VM images.

## Multistack specialist VM image

Build the combined specialist Gondolin image from `Dockerfile.panel-multistack`:

```sh
cd harness/pi-durable
docker build --platform linux/arm64 \
  -f Dockerfile.panel-multistack -t loyly/panel-multistack:oci .
gondolin build --config panel-vm-multistack-build.json \
  --output ../../.pi/harness/.state/assets/panel-multistack \
  --tag loyly-panel:multistack-v1
```

## Panel-only reassessment & audit playback

- Panel-only reassessment (leaves the original cycle outcome unchanged):
  ```sh
  bin/loyly-panel-reassess --check <reassess.json>
  bin/loyly-panel-reassess --run <reassess.json>
  ```
- Export committed Pi audit entries and bound Allure evidence to replay HTML:
  ```sh
  bin/loyly-clj export-replay <cycle-scratch>
  ```
- Render scored Allure 3 report (`awesome` + `dashboard` + `log` + `LoylyReceiptPlugin` + opt-in `plugin-agent`, `historyPath`, and `qualityGate` via `allurerc.mjs` / `loyly-allure-plugin.mjs`):
  ```sh
  bin/loyly-clj render-allure <cycle-scratch>
  bin/loyly-clj measure render --out <report-dir> --receipt-dir harness/cycles/<CC> <allure-results-dir>
  ```

## Builder CodeScene gate & offline Clojure image

- **Sandbox-fenced `code_health_review` (`codescene-tool.ts`):** When
  `CS_ACCESS_TOKEN` is set on the host, `pi-builder-extension.ts` exposes a
  host-side `code_health_review` tool to the isolated builder agent. Paths are
  fenced strictly to the builder's mounted `impl/` workspace; non-git clean
  rooms exported via `git archive` are staged into an ephemeral `git init -q`
  temp directory on the host before invoking `@codescene/codehealth-mcp`.
- **Offline Clojure 1.12 builder image (`Dockerfile.builder-clj`):** Build the
  pre-warmed offline builder image (`Java 21`, `Clojure 1.12`, `Babashka`,
  `Node.js 22`, `Squint`, pre-warmed `/opt/m2` with `_remote.repositories`
  stripped for `--network none` non-root runs):
  ```sh
  docker build -f harness/pi-durable/Dockerfile.builder-clj -t loyly-builder-clj:latest harness/pi-durable
  ```
- **Model catalog refresh & bash timeout clamping:**
  `pi-builder-extension.ts` falls back to refreshing the Pi model catalog when
  a requested model ID is absent from the initial registry, and
  `applyClampedTimeout` safely ignores `null`/`undefined` no-rewrite results
  and strips non-finite timeouts so `bash` never receives `timeout: null`.
- **Independent evidence auditing (`evidence-audit.schema.json`):**
  ```sh
  bin/loyly-clj audit-evidence --cycle <CC> --checklist <checklist.json> --verdicts <verdicts.json> \
    [--surprises <surprises.json>] [--blind <blind.json>] [--code-health <code-health.json>] \
    [--out-json <audit.json>] [--out-md <audit.md>]
  ```
- **Generation modes (`live-run.schema.json`) & OCI 1.1 qualitative study referrers:**
  Contracts default to `"generation_mode": "clean-room"` (forbidding
  `baseline_seed`) or opt into `"incremental-slice"` with a pinned prior
  `baseline_seed` (`cycle`, `source_commit`, `candidate_sha256`, optional
  `image_digest`). Attach REFI-QDA `.qdpx`/`.qdc` archives as OCI 1.1
  referrers (`application/vnd.loyly.qualitative-study.v1`) via
  `bin/loyly-clj cycle-oci attach-study <spec.json>` and
  `bin/loyly-clj cycle-oci verify-study <layout-dir>`.

## Squint build, typecheck & static analysis

```sh
# Rebuild the 6 ClojureScript -> Node ESM modules from cljs/*.cljs
npm --prefix harness/pi-durable run build:squint

# Type-check the 5 TypeScript modules (+ docker-common.d.mts)
npm --prefix harness/pi-durable run check

# Full Clojure/ClojureScript harness lint, static analysis & formal verification
bin/loyly-clj analyze
bin/loyly-clj formal
```

Read [`PRODUCTION-CANDIDATE.md`](PRODUCTION-CANDIDATE.md) before claiming a
generated app or grading panel is accepted. See
[`docs/wow/harness-session-synthesis.md`](../../docs/wow/harness-session-synthesis.md)
for the December 2026 harness evolution record.
