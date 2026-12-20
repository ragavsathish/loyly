import * as squint_core from 'squint-cljs/core.js';
import { existsSync } from 'node:fs';
import * as path from 'node:path';
import { fileURLToPath } from 'node:url';
var non_empty_QMARK_ = function (v) {
if (squint_core.string_QMARK_(v)) {
return (v.length > 0)} else {
return false};

};
var env_str = function (k, fallback) {
const v_1 = process.env[k];
if (squint_core.truth_(non_empty_QMARK_(v_1))) {
return v_1} else {
return fallback};

};
var here = path.dirname(fileURLToPath(import.meta.url));
var report_name = env_str("LOYLY_ALLURE_REPORT_NAME", "Löyly booking core");
var receipt_dir = env_str("LOYLY_RECEIPT_DIR", "");
var agent_out = env_str("LOYLY_ALLURE_AGENT_OUT", "");
var history_path = env_str("LOYLY_ALLURE_HISTORY_PATH", "");
var cycle_ledger = env_str("LOYLY_CYCLE_LEDGER", "");
var enable_quality_gate_QMARK_ = ("1" === process.env["LOYLY_ALLURE_QUALITY_GATE"]);
var label_val = function (labels, name) {
if (squint_core.truth_(Array.isArray(labels))) {
const temp__23222__auto___1 = labels.find((function (l) {
if (squint_core.truth_(l)) {
return squint_core._EQ_(l.name, name)} else {
return l};

}));
if (squint_core.truth_(temp__23222__auto___1)) {
const found_2 = temp__23222__auto___1;
return found_2.value;
};
};

};
var explicit_global_attachments = function () {
const raw_1 = env_str("LOYLY_GLOBAL_ATTACHMENTS", "").split(",").map((function (s) {
return s.trim();

})).filter(non_empty_QMARK_);
return raw_1.filter(existsSync).map(path.resolve);

};
var receipt_global_attachments = function (seen) {
if (squint_core.not(non_empty_QMARK_(receipt_dir))) {
return []} else {
const files_1 = ["score-input.json", "scores.json", "oci.json", "blind-agent-review.json", "panel-assessment.json", "code-health.json"];
return files_1.map((function (rel) {
return path.resolve(receipt_dir, rel);

})).filter((function (full) {
const and_2_3 = existsSync(full);
if (squint_core.truth_(and_2_3)) {
return squint_core.not(seen.includes(full))} else {
return and_2_3};

}));
};

};
var discover_global_attachments = function () {
const explicit_1 = explicit_global_attachments();
return explicit_1.concat(receipt_global_attachments(explicit_1));

};
var confidence_charts = [({"type": "currentStatus", "title": "Current Cycle Readiness"}), ({"type": "statusDynamics", "title": "Multi-Cycle Status Dynamics", "limit": 15}), ({"type": "statusTransitions", "title": "Confidence Gained vs Regressions", "limit": 15}), ({"type": "testingPyramid", "title": "Löyly 5-Layer Verification Pyramid", "layers": ["spec", "blind-review", "panel", "code-health", "design"]}), ({"type": "problemsDistribution", "by": "environment", "title": "Blocker & Failure Heatmap by Verification Pillar"}), ({"type": "stabilityDistribution", "title": "Stability by Feature", "groupBy": "feature", "limit": 15}), ({"type": "testBaseGrowthDynamics", "title": "Spec & Probe Coverage Growth", "limit": 15}), ({"type": "coverageDiff", "title": "Coverage Diff vs Prior Cycle"}), ({"type": "statusAgePyramid", "title": "Consecutive Cycles Passing or Failing", "limit": 15}), ({"type": "durationDynamics", "title": "Execution Duration Across Cycles", "limit": 15})];
var receipt_options = (() => {
const o_1 = ({"name": "Löyly cycle receipt"});
if (squint_core.truth_(non_empty_QMARK_(receipt_dir))) {
(o_1["receiptDir"] = receipt_dir)};
return o_1;

})();
var gap_options = (() => {
const o_1 = ({"name": "Löyly Gaps & Cycle Diff"});
if (squint_core.truth_(non_empty_QMARK_(cycle_ledger))) {
(o_1["cycleLedgerPath"] = cycle_ledger)};
return o_1;

})();
var plugins = (() => {
const p_1 = ({"awesome": ({"options": ({"reportName": report_name, "singleFile": true, "layout": "split", "groupBy": ["feature", "story"], "sections": ["charts", "timeline"], "charts": confidence_charts})}), "dashboard": ({"options": ({"reportName": `${report_name??''}${" — Confidence & Gaps Dashboard"}`, "singleFile": true, "layout": confidence_charts})}), "log": ({"options": ({"groupBy": "none"})}), "loylyReceipt": ({"import": path.join(here, "loyly-allure-plugin.mjs"), "options": receipt_options}), "loylyGaps": ({"import": path.join(here, "loyly-gap-plugin.mjs"), "options": gap_options})});
if (squint_core.truth_(non_empty_QMARK_(agent_out))) {
(p_1["agent"] = ({"options": ({"outputDir": path.resolve(agent_out), "agentName": env_str("LOYLY_AGENT_NAME", "loyly-harness"), "expectations": ({"goal": "Verify Löyly clean-room candidate, blind review, panel probes, and lifecycle measurements", "evidence": ({"required": true, "min_steps": 1, "min_attachments": 1})})})}))};
return p_1;

})();
var global_attachments = discover_global_attachments();
var panel_tools = ["OpenTelemetry", "Playwright", "Node.js"];
var report_categories = [({"id": "blocker-panel-ui", "name": "Release Blocker — Specialist Panel", "matchers": ({"statuses": ["failed", "broken"], "labels": ({"layer": "panel"})})}), ({"id": "blocker-codescene", "name": "Release Blocker — CodeScene Floor", "matchers": ({"statuses": ["failed", "broken"], "labels": ({"layer": "code-health"})})}), ({"id": "blocker-spec", "name": "Release Blocker — Spec Conformance", "matchers": ({"statuses": ["failed", "broken"], "labels": ({"layer": "spec"})})}), ({"id": "pending-blind-review", "name": "Pending blind review", "matchers": ({"statuses": ["skipped"], "message": (new RegExp("not reached: blind (subagent|human) review required", "i"))})}), ({"id": "not-reached", "name": "Not reached or blocked", "matchers": ({"statuses": ["failed", "skipped", "broken"], "message": (new RegExp("^not reached:", "i"))})}), ({"id": "vv-minimal-failure", "name": "VV-minimal gate failure", "matchers": ({"statuses": ["failed", "broken"], "labels": ({"technique": (new RegExp("^(unit|smoke|audit-trail)$"))})})}), ({"id": "panel-probe-failure", "name": "Specialist panel failure", "matchers": ({"statuses": ["failed", "broken"], "labels": ({"technique": (new RegExp("^(tracing|ui-ux|profiling|acceptance)$"))})})}), ({"id": "infra-runtime-failure", "name": "Infrastructure or runtime failure", "matchers": ({"statuses": ["broken"]})})];
var env_layer = function (ctx) {
return label_val(ctx.labels, "layer");

};
var report_environments = ({"spec-conformance": ({"name": "1. Spec Conformance (Gherkin)", "matcher": (function (ctx) {
const l_1 = env_layer(ctx);
const labels_2 = ctx.labels;
if (("spec" === l_1)) {
return true} else {
if ((l_1 == null)) {
if (!("loyly-measurements" === label_val(labels_2, "suite"))) {
if (!("fresh blind subagent" === label_val(labels_2, "tool"))) {
return squint_core.not(panel_tools.includes((() => {
const or_3_4 = label_val(labels_2, "tool");
if (squint_core.truth_(or_3_4)) {
return or_3_4} else {
return ""};

})()))} else {
return false}} else {
return false}} else {
return false}};

})}), "blind-review": ({"name": "2. Independent Blind Review", "matcher": (function (ctx) {
if (("blind-review" === env_layer(ctx))) {
return true} else {
return ("fresh blind subagent" === label_val(ctx.labels, "tool"))};

})}), "specialist-panel": ({"name": "3. Specialist Panel (UI, Races, DB, OTel)", "matcher": (function (ctx) {
const labels_5 = ctx.labels;
if (("panel" === env_layer(ctx))) {
return true} else {
const and_8_9 = panel_tools.includes((() => {
const or_6_7 = label_val(labels_5, "tool");
if (squint_core.truth_(or_6_7)) {
return or_6_7} else {
return ""};

})());
if (squint_core.truth_(and_8_9)) {
return !("loyly-measurements" === label_val(labels_5, "suite"))} else {
return and_8_9};
};

})}), "code-health": ({"name": "4. Code Health & Supply Chain", "matcher": (function (ctx) {
if (("code-health" === env_layer(ctx))) {
return true} else {
return ("loyly-measurements" === label_val(ctx.labels, "suite"))};

})}), "design-system": ({"name": "5. Design System & Compiler (L1 & L2)", "matcher": (function (ctx) {
return ("design" === env_layer(ctx));

})})});
var quality_gate_config = function () {
return ({"enabled": true, "rules": [({"maxFailures": Number(env_str("LOYLY_ALLURE_MAX_FAILURES", "0")), "minTestsCount": Number(env_str("LOYLY_ALLURE_MIN_TESTS", "1")), "successRate": Number(env_str("LOYLY_ALLURE_MIN_SUCCESS_RATE", "1"))})]});

};
var config = (() => {
const cfg_1 = ({"name": report_name, "categories": report_categories, "environments": report_environments, "plugins": plugins});
if (squint_core.truth_(non_empty_QMARK_(history_path))) {
(cfg_1["historyPath"] = path.resolve(history_path));
(cfg_1["appendHistory"] = true)};
if ((global_attachments.length > 0)) {
(cfg_1["globalAttachments"] = global_attachments)};
if (squint_core.truth_(enable_quality_gate_QMARK_)) {
(cfg_1["qualityGate"] = quality_gate_config())};
return cfg_1;

})();
var default$ = config;
export default default$
