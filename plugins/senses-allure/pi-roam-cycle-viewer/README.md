# `loyly.cycle-viewer` — Pi Roam v1 Plugin for Löyly `pi-durable` Cycles

Read-only multiplayer Pi Roam plugin that visualizes Löyly `pi-durable` cycles (`cycle-audit.sqlite`, `cycle-transcripts.sqlite`, `cycle.PROTOTYPE.sqlite`, `scores.json`, `panel-assessment.json`, `code-health.json`, and `steer/`) inside Pi Roam's Chord workspace alongside one-click deep links into the published Allure 3 report.

## Install into Pi Roam

Requires **Pi Roam** (`curl -fsSL https://pi.dev/roam/install.sh | sh`) and **Node 26.15.1+**:

```sh
pi-roam                                                         # start local Pi Roam server (port 8799)
pi-roam plugin install plugins/senses-allure/pi-roam-cycle-viewer --yes
pi-roam apply                                                   # hot-reload after edits, zero restart
```

## Verify Locally (No Running Pi Roam Needed)

```sh
cd plugins/senses-allure/pi-roam-cycle-viewer
npm test
```
