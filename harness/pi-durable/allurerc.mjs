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
var discover_global_attachments = function () {
const out_1 = [];
const explicit_2 = env_str("LOYLY_GLOBAL_ATTACHMENTS", "").split(",").map((function (s) {
return s.trim();

})).filter(non_empty_QMARK_);
for (let G__3 of squint_core.iterable(explicit_2)) {
const p_4 = G__3;
if (squint_core.truth_(existsSync(p_4))) {
out_1.push(path.resolve(p_4))}
};
if (squint_core.truth_(non_empty_QMARK_(receipt_dir))) {
for (let G__5 of squint_core.iterable(["score-input.json", "scores.json", "oci.json", "blind-agent-review.json"])) {
const rel_6 = G__5;
const full_7 = path.resolve(receipt_dir, rel_6);
if (squint_core.truth_((() => {
const and_8_9 = existsSync(full_7);
if (squint_core.truth_(and_8_9)) {
return squint_core.not(out_1.includes(full_7))} else {
return and_8_9};

})())) {
out_1.push(full_7)}
}};
return out_1;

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
var config = (() => {
const cfg_1 = ({"name": report_name, "categories": [({"id": "pending-blind-review", "name": "Pending blind review", "matchers": ({"statuses": ["skipped"], "message": (new RegExp("not reached: blind (subagent|human) review required", "i"))})}), ({"id": "not-reached", "name": "Not reached / blocked", "matchers": ({"statuses": ["failed", "skipped", "broken"], "message": (new RegExp("^not reached:", "i"))})}), ({"id": "vv-minimal-failure", "name": "VV-minimal gate failure", "matchers": ({"statuses": ["failed", "broken"], "labels": ({"technique": (new RegExp("^(unit|smoke|audit-trail)$"))})})}), ({"id": "panel-probe-failure", "name": "Specialist panel failure", "matchers": ({"statuses": ["failed", "broken"], "labels": ({"technique": (new RegExp("^(tracing|ui-ux|profiling|acceptance)$"))})})}), ({"id": "infra-runtime-failure", "name": "Infrastructure / runtime failure", "matchers": ({"statuses": ["broken"]})})], "environments": ({"lifecycle-measurements": ({"name": "Lifecycle measurements", "matcher": (function (ctx) {
return ("loyly-measurements" === label_val(ctx.labels, "suite"));

})}), "specialist-panel": ({"name": "Specialist panel", "matcher": (function (ctx) {
const labels_2 = ctx.labels;
const and_5_6 = panel_tools.includes((() => {
const or_3_4 = label_val(labels_2, "tool");
if (squint_core.truth_(or_3_4)) {
return or_3_4} else {
return ""};

})());
if (squint_core.truth_(and_5_6)) {
return !("loyly-measurements" === label_val(labels_2, "suite"))} else {
return and_5_6};

})}), "blind-review": ({"name": "Blind review", "matcher": (function (ctx) {
return ("fresh blind subagent" === label_val(ctx.labels, "tool"));

})}), "black-box-grader": ({"name": "Black-box grader", "matcher": (function (ctx) {
const labels_7 = ctx.labels;
if (!("loyly-measurements" === label_val(labels_7, "suite"))) {
return !("fresh blind subagent" === label_val(labels_7, "tool"))} else {
return false};

})})}), "plugins": plugins});
if (squint_core.truth_(non_empty_QMARK_(history_path))) {
(cfg_1["historyPath"] = path.resolve(history_path));
(cfg_1["appendHistory"] = true)};
if ((global_attachments.length > 0)) {
(cfg_1["globalAttachments"] = global_attachments)};
if (squint_core.truth_(enable_quality_gate_QMARK_)) {
(cfg_1["qualityGate"] = ({"enabled": true, "rules": [({"maxFailures": Number(env_str("LOYLY_ALLURE_MAX_FAILURES", "0")), "minTestsCount": Number(env_str("LOYLY_ALLURE_MIN_TESTS", "1")), "successRate": Number(env_str("LOYLY_ALLURE_MIN_SUCCESS_RATE", "1"))})]}))};
return cfg_1;

})();
var default$ = config;
export default default$
