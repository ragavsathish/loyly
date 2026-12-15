# Plugin: OCI 1.1 Supply Chain & Deep Secret Scanner

Optional Löyly plugin for immutable Cycle-as-OCI packaging, Pulumi BuildKit/Compose deployment stacks, OCI 1.1 referrers (`pi-provenance`, `infra-state`), and Grype-style deep OCI secret scanning (`bin/loyly-oci-scan`).

- **Not required for Core Löyly:** Core clean-room cycles (`fence.sh` → build → grade → `score.clj` → `scoreboard.clj`) run with zero OCI or Pulumi dependencies.
- **Pulumi Deploy Stack:** [`deploy/`](deploy/README.md) (`npm --prefix plugins/oci-supply-chain/deploy install && npm --prefix plugins/oci-supply-chain/deploy run check`)
- **Portable Scanner Skill:** [`skills/loyly-oci-scan/SKILL.md`](skills/loyly-oci-scan/SKILL.md)
- **CLI Entrypoints:** `bin/loyly-oci-scan`, `bin/loyly-clj cycle-oci`
- **Specs:** `@cycle-020`, `@cycle-021`, `@cycle-033`
