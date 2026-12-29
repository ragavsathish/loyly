import { existsSync } from 'node:fs';
import * as path from 'node:path';
import { fileURLToPath } from 'node:url';

const nonEmpty = (v) => typeof v === 'string' && v.length > 0;
const envStr = (k, fallback) => (nonEmpty(process.env[k]) ? process.env[k] : fallback);
const labelVal = (labels, name) => (Array.isArray(labels) ? labels.find((l) => l && l.name === name)?.value : undefined);

const here = path.dirname(fileURLToPath(import.meta.url));
const reportName = envStr('LOYLY_ALLURE_REPORT_NAME', 'Löyly booking core');
const receiptDir = envStr('LOYLY_RECEIPT_DIR', '');
const agentOut = envStr('LOYLY_ALLURE_AGENT_OUT', '');
const historyPath = envStr('LOYLY_ALLURE_HISTORY_PATH', '');
const cycleLedger = envStr('LOYLY_CYCLE_LEDGER', '');
const enableQualityGate = process.env.LOYLY_ALLURE_QUALITY_GATE === '1';

function discoverGlobalAttachments() {
  const explicit = envStr('LOYLY_GLOBAL_ATTACHMENTS', '')
    .split(',')
    .map((s) => s.trim())
    .filter((s) => nonEmpty(s) && existsSync(s))
    .map((s) => path.resolve(s));
  if (!nonEmpty(receiptDir)) return explicit;
  const receipts = ['score-input.json', 'scores.json', 'oci.json', 'blind-agent-review.json', 'panel-assessment.json', 'code-health.json']
    .map((rel) => path.resolve(receiptDir, rel))
    .filter((full) => existsSync(full) && !explicit.includes(full));
  return explicit.concat(receipts);
}

const confidenceCharts = [
  { type: 'currentStatus', title: 'Current Cycle Readiness' },
  { type: 'statusDynamics', title: 'Multi-Cycle Status Dynamics', limit: 15 },
  { type: 'statusTransitions', title: 'Confidence Gained vs Regressions', limit: 15 },
  { type: 'testingPyramid', title: 'Löyly 5-Layer Verification Pyramid', layers: ['spec', 'blind-review', 'panel', 'code-health', 'design'] },
  { type: 'problemsDistribution', by: 'environment', title: 'Blocker & Failure Heatmap by Verification Pillar' },
  { type: 'stabilityDistribution', title: 'Stability by Feature', groupBy: 'feature', limit: 15 },
  { type: 'testBaseGrowthDynamics', title: 'Spec & Probe Coverage Growth', limit: 15 },
  { type: 'coverageDiff', title: 'Coverage Diff vs Prior Cycle' },
  { type: 'statusAgePyramid', title: 'Consecutive Cycles Passing or Failing', limit: 15 },
  { type: 'durationDynamics', title: 'Execution Duration Across Cycles', limit: 15 },
];

const receiptOptions = { name: 'Löyly cycle receipt', ...(nonEmpty(receiptDir) ? { receiptDir } : {}) };
const gapOptions = { name: 'Löyly Gaps & Cycle Diff', ...(nonEmpty(cycleLedger) ? { cycleLedgerPath: cycleLedger } : {}) };

const plugins = {
  awesome: { options: { reportName, singleFile: true, layout: 'split', groupBy: ['feature', 'story'], sections: ['charts', 'timeline'], charts: confidenceCharts } },
  dashboard: { options: { reportName: `${reportName} — Confidence & Gaps Dashboard`, singleFile: true, layout: confidenceCharts } },
  log: { options: { groupBy: 'none' } },
  loylyReceipt: { import: path.join(here, 'loyly-allure-plugin.mjs'), options: receiptOptions },
  loylyGaps: { import: path.join(here, 'loyly-gap-plugin.mjs'), options: gapOptions },
  ...(nonEmpty(agentOut)
    ? {
        agent: {
          options: {
            outputDir: path.resolve(agentOut),
            agentName: envStr('LOYLY_AGENT_NAME', 'loyly-harness'),
            expectations: {
              goal: 'Verify Löyly clean-room candidate, blind review, panel probes, and lifecycle measurements',
              evidence: { required: true, min_steps: 1, min_attachments: 1 },
            },
          },
        },
      }
    : {}),
};

const panelTools = ['OpenTelemetry', 'Playwright', 'Node.js'];
const categories = [
  { id: 'blocker-panel-ui', name: 'Release Blocker — Specialist Panel', matchers: { statuses: ['failed', 'broken'], labels: { layer: 'panel' } } },
  { id: 'blocker-codescene', name: 'Release Blocker — CodeScene Floor', matchers: { statuses: ['failed', 'broken'], labels: { layer: 'code-health' } } },
  { id: 'blocker-spec', name: 'Release Blocker — Spec Conformance', matchers: { statuses: ['failed', 'broken'], labels: { layer: 'spec' } } },
  { id: 'pending-blind-review', name: 'Pending blind review', matchers: { statuses: ['skipped'], message: /not reached: blind (subagent|human) review required/i } },
  { id: 'not-reached', name: 'Not reached or blocked', matchers: { statuses: ['failed', 'skipped', 'broken'], message: /^not reached:/i } },
  { id: 'vv-minimal-failure', name: 'VV-minimal gate failure', matchers: { statuses: ['failed', 'broken'], labels: { technique: /^(unit|smoke|audit-trail)$/ } } },
  { id: 'panel-probe-failure', name: 'Specialist panel failure', matchers: { statuses: ['failed', 'broken'], labels: { technique: /^(tracing|ui-ux|profiling|acceptance)$/ } } },
  { id: 'infra-runtime-failure', name: 'Infrastructure or runtime failure', matchers: { statuses: ['broken'] } },
];

const environments = {
  'spec-conformance': {
    name: '1. Spec Conformance (Gherkin)',
    matcher: (ctx) => {
      const layer = labelVal(ctx.labels, 'layer');
      if (layer === 'spec') return true;
      if (layer != null) return false;
      const tool = labelVal(ctx.labels, 'tool') || '';
      return labelVal(ctx.labels, 'suite') !== 'loyly-measurements' && tool !== 'fresh blind subagent' && !panelTools.includes(tool);
    },
  },
  'blind-review': {
    name: '2. Independent Blind Review',
    matcher: (ctx) => labelVal(ctx.labels, 'layer') === 'blind-review' || labelVal(ctx.labels, 'tool') === 'fresh blind subagent',
  },
  'specialist-panel': {
    name: '3. Specialist Panel (UI, Races, DB, OTel)',
    matcher: (ctx) =>
      labelVal(ctx.labels, 'layer') === 'panel' ||
      (panelTools.includes(labelVal(ctx.labels, 'tool') || '') && labelVal(ctx.labels, 'suite') !== 'loyly-measurements'),
  },
  'code-health': {
    name: '4. Code Health & Supply Chain',
    matcher: (ctx) => labelVal(ctx.labels, 'layer') === 'code-health' || labelVal(ctx.labels, 'suite') === 'loyly-measurements',
  },
  'design-system': {
    name: '5. Design System & Compiler (L1 & L2)',
    matcher: (ctx) => labelVal(ctx.labels, 'layer') === 'design',
  },
};

const globalAttachments = discoverGlobalAttachments();
const config = {
  name: reportName,
  categories,
  environments,
  plugins,
  ...(nonEmpty(historyPath) ? { historyPath: path.resolve(historyPath), appendHistory: true } : {}),
  ...(globalAttachments.length > 0 ? { globalAttachments } : {}),
  ...(enableQualityGate
    ? {
        qualityGate: {
          enabled: true,
          rules: [{
            maxFailures: Number(envStr('LOYLY_ALLURE_MAX_FAILURES', '0')),
            minTestsCount: Number(envStr('LOYLY_ALLURE_MIN_TESTS', '1')),
            successRate: Number(envStr('LOYLY_ALLURE_MIN_SUCCESS_RATE', '1')),
          }],
        },
      }
    : {}),
};

export default config;
