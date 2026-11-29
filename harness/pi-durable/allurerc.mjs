// Official Allure 3 configuration for Löyly cycles, panels, and lifecycle measurements.
// Enables awesome + dashboard + log + custom LoylyReceiptPlugin, plus opt-in
// @allurereport/plugin-agent, cross-cycle history, globalAttachments, and QualityGate.
import { existsSync } from "node:fs";
import path from "node:path";
import { fileURLToPath } from "node:url";

const here = path.dirname(fileURLToPath(import.meta.url));
const reportName = process.env.LOYLY_ALLURE_REPORT_NAME || "Löyly booking core";
const receiptDir = process.env.LOYLY_RECEIPT_DIR || "";
const agentOut = process.env.LOYLY_ALLURE_AGENT_OUT || "";
const historyPath = process.env.LOYLY_ALLURE_HISTORY_PATH || "";
const enableQualityGate = process.env.LOYLY_ALLURE_QUALITY_GATE === "1";

const labelVal = (labels, name) =>
  (Array.isArray(labels) ? labels : []).find((l) => l?.name === name)?.value;

const discoverGlobalAttachments = () => {
  const out = [];
  const explicit = (process.env.LOYLY_GLOBAL_ATTACHMENTS || "")
    .split(",")
    .map((s) => s.trim())
    .filter(Boolean);
  for (const p of explicit) {
    if (existsSync(p)) out.push(path.resolve(p));
  }
  if (receiptDir) {
    for (const rel of ["score-input.json", "scores.json", "oci.json", "blind-agent-review.json"]) {
      const full = path.resolve(receiptDir, rel);
      if (existsSync(full) && !out.includes(full)) out.push(full);
    }
  }
  return out;
};

const plugins = {
  awesome: {
    options: {
      reportName,
      singleFile: true,
      groupBy: ["feature", "story"],
    },
  },
  dashboard: {
    options: {
      reportName: `${reportName} — Dashboard`,
      singleFile: true,
    },
  },
  log: {
    options: {
      groupBy: "none",
    },
  },
  loylyReceipt: {
    import: path.join(here, "loyly-allure-plugin.mjs"),
    options: {
      name: "Löyly cycle receipt",
      ...(receiptDir ? { receiptDir } : {}),
    },
  },
};

if (agentOut) {
  plugins.agent = {
    options: {
      outputDir: path.resolve(agentOut),
      agentName: process.env.LOYLY_AGENT_NAME || "loyly-harness",
      expectations: {
        goal: "Verify Löyly clean-room candidate, blind review, panel probes, and lifecycle measurements",
        evidence: {
          required: true,
          min_steps: 1,
          min_attachments: 1,
        },
      },
    },
  };
}

const globalAttachments = discoverGlobalAttachments();

export default {
  name: reportName,
  ...(historyPath ? { historyPath: path.resolve(historyPath), appendHistory: true } : {}),
  ...(globalAttachments.length > 0 ? { globalAttachments } : {}),
  categories: [
    {
      id: "pending-blind-review",
      name: "Pending blind review",
      matchers: {
        statuses: ["skipped"],
        message: /not reached: blind (subagent|human) review required/i,
      },
    },
    {
      id: "not-reached",
      name: "Not reached / blocked",
      matchers: {
        statuses: ["failed", "skipped", "broken"],
        message: /^not reached:/i,
      },
    },
    {
      id: "vv-minimal-failure",
      name: "VV-minimal gate failure",
      matchers: {
        statuses: ["failed", "broken"],
        labels: { technique: /^(unit|smoke|audit-trail)$/ },
      },
    },
    {
      id: "panel-probe-failure",
      name: "Specialist panel failure",
      matchers: {
        statuses: ["failed", "broken"],
        labels: { technique: /^(tracing|ui-ux|profiling|acceptance)$/ },
      },
    },
    {
      id: "infra-runtime-failure",
      name: "Infrastructure / runtime failure",
      matchers: {
        statuses: ["broken"],
      },
    },
  ],
  environments: {
    "lifecycle-measurements": {
      name: "Lifecycle measurements",
      matcher: ({ labels }) => labelVal(labels, "suite") === "loyly-measurements",
    },
    "specialist-panel": {
      name: "Specialist panel",
      matcher: ({ labels }) =>
        ["OpenTelemetry", "Playwright", "Node.js"].includes(labelVal(labels, "tool") || "") &&
        labelVal(labels, "suite") !== "loyly-measurements",
    },
    "blind-review": {
      name: "Blind review",
      matcher: ({ labels }) => labelVal(labels, "tool") === "fresh blind subagent",
    },
    "black-box-grader": {
      name: "Black-box grader",
      matcher: ({ labels }) =>
        labelVal(labels, "suite") !== "loyly-measurements" &&
        labelVal(labels, "tool") !== "fresh blind subagent",
    },
  },
  ...(enableQualityGate
    ? {
        qualityGate: {
          enabled: true,
          rules: [
            {
              maxFailures: Number(process.env.LOYLY_ALLURE_MAX_FAILURES ?? "0"),
              minTestsCount: Number(process.env.LOYLY_ALLURE_MIN_TESTS ?? "1"),
              successRate: Number(process.env.LOYLY_ALLURE_MIN_SUCCESS_RATE ?? "1"),
            },
          ],
        },
      }
    : {}),
  plugins,
};
