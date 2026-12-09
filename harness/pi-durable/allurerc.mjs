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
const files_1 = ["score-input.json", "scores.json", "oci.json", "blind-agent-review.json"];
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
var receipt_options = (() => {
const o_1 = ({"name": "Löyly cycle receipt"});
if (squint_core.truth_(non_empty_QMARK_(receipt_dir))) {
(o_1["receiptDir"] = receipt_dir)};
return o_1;

})();
var plugins = (() => {
const p_1 = ({"awesome": ({"options": ({"reportName": report_name, "singleFile": true, "groupBy": ["feature", "story"]})}), "dashboard": ({"options": ({"reportName": `${report_name??''}${" — Dashboard"}`, "singleFile": true})}), "log": ({"options": ({"groupBy": "none"})}), "loylyReceipt": ({"import": path.join(here, "loyly-allure-plugin.mjs"), "options": receipt_options})});
if (squint_core.truth_(non_empty_QMARK_(agent_out))) {
(p_1["agent"] = ({"options": ({"outputDir": path.resolve(agent_out), "agentName": env_str("LOYLY_AGENT_NAME", "loyly-harness"), "expectations": ({"goal": "Verify Löyly clean-room candidate, blind review, panel probes, and lifecycle measurements", "evidence": ({"required": true, "min_steps": 1, "min_attachments": 1})})})}))};
return p_1;

})();
var global_attachments = discover_global_attachments();
var panel_tools = ["OpenTelemetry", "Playwright", "Node.js"];
var report_categories = [({"id": "pending-blind-review", "name": "Pending blind review", "matchers": ({"statuses": ["skipped"], "message": (new RegExp("not reached: blind (subagent|human) review required", "i"))})}), ({"id": "not-reached", "name": "Not reached / blocked", "matchers": ({"statuses": ["failed", "skipped", "broken"], "message": (new RegExp("^not reached:", "i"))})}), ({"id": "vv-minimal-failure", "name": "VV-minimal gate failure", "matchers": ({"statuses": ["failed", "broken"], "labels": ({"technique": (new RegExp("^(unit|smoke|audit-trail)$"))})})}), ({"id": "panel-probe-failure", "name": "Specialist panel failure", "matchers": ({"statuses": ["failed", "broken"], "labels": ({"technique": (new RegExp("^(tracing|ui-ux|profiling|acceptance)$"))})})}), ({"id": "infra-runtime-failure", "name": "Infrastructure / runtime failure", "matchers": ({"statuses": ["broken"]})})];
var report_environments = ({"lifecycle-measurements": ({"name": "Lifecycle measurements", "matcher": (function (ctx) {
return ("loyly-measurements" === label_val(ctx.labels, "suite"));

})}), "specialist-panel": ({"name": "Specialist panel", "matcher": (function (ctx) {
const labels_1 = ctx.labels;
const and_4_5 = panel_tools.includes((() => {
const or_2_3 = label_val(labels_1, "tool");
if (squint_core.truth_(or_2_3)) {
return or_2_3} else {
return ""};

})());
if (squint_core.truth_(and_4_5)) {
return !("loyly-measurements" === label_val(labels_1, "suite"))} else {
return and_4_5};

})}), "blind-review": ({"name": "Blind review", "matcher": (function (ctx) {
return ("fresh blind subagent" === label_val(ctx.labels, "tool"));

})}), "black-box-grader": ({"name": "Black-box grader", "matcher": (function (ctx) {
const labels_6 = ctx.labels;
if (!("loyly-measurements" === label_val(labels_6, "suite"))) {
return !("fresh blind subagent" === label_val(labels_6, "tool"))} else {
return false};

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
