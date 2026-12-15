---
name: loyly-oci-scan
description: Deep-scan OCI image layouts, OCI/docker-save archives, local Docker images, and remote registry images plus attached OCI 1.1 referrers (provenance SQLite, Pulumi/Terraform/K8s infra-state JSON, REFI-QDA ZIP studies) for leaked secrets, sensitive keys, suspicious filenames, and host home path leaks using bin/loyly-oci-scan (Grype-style CLI with JSON, table, and SARIF 2.1.0 output).
---

# Löyly OCI Secret Scanner Skill

Use this skill whenever building, sealing, auditing, or publishing OCI container
images and OCI 1.1 referrer bundles (provenance, infra-state, qualitative
studies) to verify that no credentials, private keys, unredacted state secrets,
or host user paths leak into the artifact.

Works standalone on any OCI image, archive, local Docker image, or registry ref
from **any** coding agent using `bin/loyly-oci-scan` (or
`bin/loyly-clj cycle-oci scan-oci`).

## Non-Negotiable Security Rules

1. **Never print or inspect raw secrets.** `bin/loyly-oci-scan` masks every
   finding across JSON, table, and SARIF 2.1.0 output. When triaging a finding,
   inspect structure/key names and fix the generator/redactor — never dump raw
   matched secret values into chat, logs, Allure attachments, or git.
2. **Always scan OCI 1.1 referrers on registry targets.** Remote `registry:`
   scans automatically run `oras discover` and pull attached `pi-provenance`,
   `infra-state`, and `qualitative-study` referrers alongside the primary image.
   Only pass `--no-referrers` when explicitly auditing a base image alone.
3. **Treat non-zero exit (`1`) as a hard release blocker.** Do not push a cycle
   image or referrer bundle to a public/shared registry (`ghcr.io`, etc.) while
   blocking findings (`>= --fail-on`, default `MEDIUM`) remain unresolved.
4. **Never copy or log registry tokens.** Authenticate `oras` via stdin from an
   environment variable (`printf '%s' "$GHCR_TOKEN" | oras login ghcr.io -u <user> --password-stdin`)
   without echoing the token.

## Supported Targets (Grype-Style Prefixes)

| Prefix | Example | What Gets Materialized & Scanned |
| --- | --- | --- |
| `oci-dir:` | `oci-dir:./cycle-11-layout` | Local OCI Image Layout (`index.json` + `blobs/sha256/*`, recursive nested indexes) |
| `oci-archive:` | `oci-archive:./cycle-11.tar` | OCI layout `.tar`/`.tar.gz` OR `docker save` archive (`manifest.json` + layer tars) |
| `docker:` | `docker:loyly:cycle-11` | Local Docker daemon image exported via `docker save` |
| `registry:` | `registry:ghcr.io/ragavsathish/loyly:cycle-11` | Primary image via `oras copy --to-oci-layout` **plus** every attached OCI 1.1 referrer via `oras discover` + `manifest fetch` + `blob fetch` |

*(Bare local directories default to `oci-dir:`; bare local files default to `oci-archive:`.)*

## What the Deep Walker Inspects

Every manifest in the target (and its discovered OCI 1.1 referrers) is walked
across all artifact types:

1. **Manifest Annotations:** credential patterns and host home path leaks.
2. **Image Config (`config.json`):** `Env` (`KEY=VAL` sensitive var names +
   credential regexes), `Labels` (sensitive keys), `Cmd`, `Entrypoint`, and
   `history[].created_by` build layers.
3. **Rootfs Tar Layers (`.tar` / `.tar.gz`):**
   - Suspicious filenames **anywhere** in the layer (`.env*`, `id_rsa`,
     `id_ed25519`, `.netrc`, `.pypirc`, `credentials.json`,
     `service-account*.json`, `*.pem`, `*.key`, `*.p12`, `*.pfx` — excluding
     standard read-only OS public CA bundles like `etc/ssl/cert.pem`, while
     still flagging `/etc/ssl/private/`).
   - Batch `gitleaks detect --no-git` + built-in credential regexes + JSON
     sensitive keys + host home path leaks across authored paths (`/app/`,
     `/cycle/`, `/workspace/`, `/srv/`, `/opt/`, `/root/`, `/home/`, `/tmp/`,
     `/var/tmp/`, top-level files, and any suspicious filename; pass
     `--all-paths` to scan the entire rootfs).
4. **JSON Referrer Layers (`pulumi-state.json`, `provenance.json`, `infra-state-meta.json`):**
   `gitleaks` + credential patterns + recursive detection of unredacted values
   under sensitive JSON keys (`secret`, `ciphertext`, `password`, `token`,
   `private_key`, `access_key`, `api_key`, `client_secret`, `auth_token`,
   `encryption_key`) + host path leaks.
5. **SQLite Referrer Layers (`cycle-audit.sqlite`, `session-lineage.sqlite`, `k8s-state.sqlite`):**
   Full logical SQL dump via `sqlite3 <blob> .dump` (with UTF-8 raw fallback)
   scanned via `gitleaks` + credential patterns + host path leaks.
6. **ZIP / REFI-QDA Referrer Layers (`*.qdpx`, `*.zip`):**
   Enumerates entries via `ZipFile`, checks suspicious filenames, and batch-scans
   extracted text/XML/JSON entries via `gitleaks` + rules + host path leaks.

## Standard Workflow

### 1. Pre-flight Tool Check

Verify required host tools are available (`gitleaks` and `sqlite3` are optional
with built-in fallbacks, `oras` is required for `registry:`, `docker` is
required for `docker:`):

```sh
for cmd in bb tar gitleaks sqlite3 oras docker; do
  printf "%-10s %s\n" "$cmd" "$(command -v "$cmd" 2>/dev/null || echo missing)"
done
```

### 2. Pre-Push Local Gate (Before `cycle-oci push` / `push-referrers`)

Scan the staged OCI layout or built image before anything leaves the machine:

```sh
# Local OCI layout directory (image + staged referrers)
bin/loyly-oci-scan oci-dir:/abs/path/to/oci-layout --format table

# Local OCI/docker-save tar archive
bin/loyly-oci-scan oci-archive:/abs/path/to/cycle-NN.tar --format table

# Local Docker image
bin/loyly-oci-scan docker:loyly:cycle-NN --format table
```

### 3. Remote Registry Audit (Image + All OCI 1.1 Referrers)

Audit an already-pushed cycle tag (including `pi-provenance`, `infra-state`,
and `qualitative-study` referrers):

```sh
bin/loyly-oci-scan registry:ghcr.io/<owner>/<repo>:cycle-NN --format table
```

### 4. Machine-Readable Receipts & SARIF 2.1.0 for CI / Code Scanning

```sh
# Canonical loyly.oci-secret-scan.v1 JSON report
bin/loyly-oci-scan registry:ghcr.io/<owner>/<repo>:cycle-NN \
  --format json --out /abs/path/to/oci-secret-scan.json

# SARIF 2.1.0 report for GitHub Code Scanning / security gates
bin/loyly-oci-scan registry:ghcr.io/<owner>/<repo>:cycle-NN \
  --format sarif --fail-on high --out /abs/path/to/oci-secret-scan.sarif
```

### 5. CLI Flags & Exit Codes

| Flag | Default | Purpose |
| --- | --- | --- |
| `--format <fmt>` | `json` | Output format: `json`, `table`, or `sarif` (SARIF 2.1.0) |
| `--fail-on <sev>` | `medium` | Minimum blocking severity: `critical`, `high`, `medium`, `low` |
| `--out <file>` | stdout | Write report to file (relative paths resolve from caller `$PWD`) |
| `--all-paths` | `false` | Scan all non-binary paths in tar layers instead of authored + suspicious paths |
| `--no-referrers` | `false` | Skip `oras discover` referrer fetch on `registry:` targets |

- **Exit `0`:** `clean == true` (zero findings at or above `--fail-on`).
- **Exit `1`:** `clean == false` (one or more blocking findings detected).
- **Exit `2`:** Invalid CLI arguments or unreadable target.

## Triaging & Remediating Findings

| Severity | Rule ID(s) | Typical Root Cause & Fix |
| --- | --- | --- |
| `CRITICAL` | Gitleaks rule IDs, `anthropic-key`, `openai-proj-key`, `github-*-pat`, `aws-access-key`, `pem-private-key`, `slack-token`, `google-api-key`, `npm-access-token`, `db-uri-credentials` | Rotate/revoke the leaked credential immediately if pushed; remove from Dockerfile/app/state, re-redact via `cycle-oci attach-infra-state` (redaction enabled) or `capture-transcript`, rebuild and re-scan. |
| `HIGH` | `suspicious-secret-filename`, `unredacted-sensitive-env-var`, `unredacted-sensitive-json-key`, `bearer-token` | Exclude `.env`/key files via `.dockerignore`; inject runtime secrets via container env at deploy time instead of baking into `ENV`; ensure `redact: true` on `attach-infra-state`. |
| `MEDIUM` | `host-home-path-leak` | Scrub `/home/<user>/` or `/Users/<user>/` from transcripts, provenance, or state exports before packaging (allowlisted container users like `node`, `app`, `loyly`, `kipina`, `runner`, `nonroot`, `ubuntu` are already permitted). |

## Verification Contract

The scanner's behavior is pinned by executable Gherkin scenario `@cycle-033` in
[`harness/specs/cycle.spec.feature`](../../../../harness/specs/cycle.spec.feature) and
implemented across:

- `harness/loyly-clj/src/loyly/oci/scanner_rules.cljc` (pure `.cljc` rules, masking, JSON/table/SARIF renderers)
- `harness/loyly-clj/src/loyly/oci/scanner_sources.clj` (target parsing, archive/docker/ORAS + referrer materialization)
- `harness/loyly-clj/src/loyly/oci/scanner.clj` (deep manifest, config, tar, JSON, SQLite, and ZIP walker)
- `bin/loyly-oci-scan` (standalone CLI wrapper)
