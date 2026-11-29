# harness/deploy — Pulumi Docker-Compose-as-Code & BuildKit OCI Module

Local, cloud-account-free (`file://` backend) Pulumi Automation API stack for Löyly:

- **`build-oci` (`@pulumi/docker-build`)**: BuildKit OCI image builds with `contextHash` reproducibility, local Docker daemon load, and optional tar export / push. Enabled via `"engine": "pulumi"` in `bin/loyly-clj cycle-oci build <spec.json>`.
- **`deploy` (`@pulumi/docker`)**: Hardened multi-container stacks as typed TypeScript code (private internal network, optional persistent volume, hardened sidecars, non-root app container with `CapDrop: ["ALL"]`, `no-new-privileges:true`, `init: true`, and loopback-only port publishing).

## Setup

```sh
curl -fsSL https://get.pulumi.com | sh
npm --prefix harness/deploy install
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
npm --prefix harness/deploy run check
```
