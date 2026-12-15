# plugins/oci-supply-chain/deploy — Pulumi Docker-Compose-as-Code & BuildKit OCI Module

Local, cloud-account-free (`file://` backend) Pulumi Automation API stack for Löyly:

- **`build-oci` (`@pulumi/docker-build`)**: BuildKit OCI image builds with `contextHash` reproducibility, local Docker daemon load, and optional tar export / push. Enabled via `"engine": "pulumi"` in `bin/loyly-clj cycle-oci build <spec.json>`.
- **`deploy` (`@pulumi/docker`)**: Hardened multi-container stacks as typed TypeScript code (private internal network, optional persistent volume, hardened sidecars, non-root app container with `CapDrop: ["ALL"]`, `no-new-privileges:true`, `init: true`, and loopback-only port publishing).

## Setup

```sh
curl -fsSL https://get.pulumi.com | sh
npm --prefix plugins/oci-supply-chain/deploy install
```

## Usage

```sh
# Validate clean-room deploy policy (non-root, image pin, valid caps/ports)
bin/loyly-clj cycle-oci deploy check <deploy-spec.json>

# Preview, bring up, inspect outputs, and tear down
bin/loyly-clj cycle-oci deploy preview <deploy-spec.json>
bin/loyly-clj cycle-oci deploy up <deploy-spec.json>
bin/loyly-clj cycle-oci deploy outputs <deploy-spec.json>
bin/loyly-clj cycle-oci deploy destroy <deploy-spec.json>

# Type-check
npm --prefix plugins/oci-supply-chain/deploy run check

# Seal infra state (pulumi | terraform | kubernetes-sqlite | kubernetes-etcd | aws-cdk)
# into an OCI 1.1 referrer layer and emit formal-schema-valid Allure evidence
bin/loyly-clj cycle-oci attach-infra-state <attach-spec.json>
bin/loyly-clj cycle-oci verify-infra-state <oci-layout-dir>

# Scan state/artifacts for secrets (gitleaks) and inspect/push OCI 1.1 referrers (oras)
bin/loyly-clj cycle-oci scan-secrets <file>
bin/loyly-clj cycle-oci discover <oci-layout-or-ref>
bin/loyly-clj cycle-oci push-referrers <oci-layout-dir> <registry-ref>
```

### Single-Step Deploy + Auto-Attach Infra State

Include `"layout_dir"` (and optional `"cycle"`, `"allure_out_dir"`, `"update_receipt": true`) directly in the `deploy up` spec JSON to automatically export Pulumi stack state, redact secret fields (`gitleaks` + structural JSON redactor), seal the OCI 1.1 referrer layer, emit Allure `deploy/configuration` evidence, and update `harness/cycles/<CC>/oci.json` in one call:

```sh
bin/loyly-clj cycle-oci deploy up /path/to/deploy-spec.json
```

Pass `"layout_dir"` to `bin/loyly-clj measure run` (e.g. `vv-minimal` / `audit-trail`) to verify both `provenance_manifest_digest` and `infra_state_manifest_digest` / `infra_state_sha256` against the OCI 1.1 layout with zero drift.

### Supported Infra State OCI 1.1 Layer Media Types

| `engine` | Format | OCI Layer Media Type |
| --- | --- | --- |
| `pulumi` | Stack export JSON (auto-redacted) | `application/vnd.loyly.infra-state.pulumi.v1+json` |
| `terraform` | `terraform.tfstate` JSON (auto-redacted) | `application/vnd.loyly.infra-state.terraform.v1+json` |
| `kubernetes-sqlite` | K3s/Kine SQLite (`VACUUM INTO`) | `application/vnd.loyly.infra-state.k8s-sqlite.v1+sqlite3` |
| `kubernetes-etcd` | etcd snapshot blob | `application/vnd.loyly.infra-state.k8s-etcd.v1+octet-stream` |
| `aws-cdk` | CDK assembly / CFN stack JSON (auto-redacted) | `application/vnd.loyly.infra-state.aws-cdk.v1+json` |
