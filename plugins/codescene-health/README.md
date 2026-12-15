# Plugin: CodeScene Code Health Gate

Optional Löyly plugin enforcing a minimum CodeScene Code Health floor (`10.00 / 10.00`) during clean-room builder sessions and evidence auditing.

- **Not required for Core Löyly:** Clean-room builds and grading work without `CS_ACCESS_TOKEN` or CodeScene MCP; when absent, the builder omits `code_health_review`.
- **Host-Fenced MCP Bridge:** [`harness/pi-durable/codescene-tool.ts`](../../harness/pi-durable/codescene-tool.ts) (co-located with `harness/pi-durable/node_modules` for Node ESM resolution of `@earendil-works/pi-durable`, with ephemeral `git init` staging for non-git clean rooms).
- **Receipt Evaluator:** [`harness/loyly-clj/src/loyly/code_health.cljc`](../../harness/loyly-clj/src/loyly/code_health.cljc) (`loyly.code-health.v1`)
- **Specs:** `@cycle-029`
