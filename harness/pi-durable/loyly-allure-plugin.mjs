import * as squint_core from 'squint-cljs/core.js';
import { createHash } from 'node:crypto';
import { existsSync, readFileSync } from 'node:fs';
import * as path from 'node:path';
var non_empty_QMARK_ = function (v) {
if (squint_core.string_QMARK_(v)) {
return (v.length > 0)} else {
return false};

};
var first_non_empty = /* @__PURE__ */ (() => {
const impl23_1 = (function (xs) {
return squint_core.some((function (_PERCENT_1) {
if (squint_core.truth_(non_empty_QMARK_(_PERCENT_1))) {
return _PERCENT_1;
};

}), xs);

});
const f21 = (function (...rest22) {
const self__23132__auto___2 = this;
return impl23_1.call(self__23132__auto___2, (((rest22.length === 0)) ? (null) : (rest22)));

});
(f21["squint$lang$variadic"] = impl23_1);
return f21;

})();
var sha256_bytes = function (buf) {
return createHash("sha256").update(buf).digest("hex");

};
var read_json_with_digest = function (file_path) {
if (squint_core.truth_((() => {
const and_1_2 = non_empty_QMARK_(file_path);
if (squint_core.truth_(and_1_2)) {
return existsSync(file_path)} else {
return and_1_2};

})())) {
try{
const raw_3 = readFileSync(file_path);
return ({"path": path.resolve(file_path), "sha256": sha256_bytes(raw_3), "size_bytes": raw_3.length, "data": JSON.parse(raw_3.toString("utf8"))});
}
catch(__4){
return null;
}
;
};

};
var pick_first_existing = function (candidates) {
const or_3_4 = squint_core.some((function (_PERCENT_1) {
if (squint_core.truth_((() => {
const and_1_2 = non_empty_QMARK_(_PERCENT_1);
if (squint_core.truth_(and_1_2)) {
return existsSync(_PERCENT_1)} else {
return and_1_2};

})())) {
return _PERCENT_1;
};

}), candidates);
if (squint_core.truth_(or_3_4)) {
return or_3_4} else {
return null};

};
var prop = function (obj, k) {
if (squint_core.truth_(obj)) {
return obj[k];
};

};
var format_manifest = function (m) {
return ({"digest": (() => {
const or_1_2 = m.digest;
if (squint_core.truth_(or_1_2)) {
return or_1_2} else {
return null};

})(), "mediaType": (() => {
const or_3_4 = m.mediaType;
if (squint_core.truth_(or_3_4)) {
return or_3_4} else {
return null};

})(), "artifactType": (() => {
const or_5_6 = m.artifactType;
if (squint_core.truth_(or_5_6)) {
return or_5_6} else {
return null};

})(), "size": ((!(m.size == null)) ? (m.size) : (null)), "annotations": (() => {
const or_7_8 = m.annotations;
if (squint_core.truth_(or_7_8)) {
return or_7_8} else {
return ({})};

})()});

};
var read_oci_layout_summary = function (layout_dir) {
if (squint_core.truth_(non_empty_QMARK_(layout_dir))) {
const temp__23222__auto___1 = read_json_with_digest(path.join(layout_dir, "index.json"));
if (squint_core.truth_(temp__23222__auto___1)) {
const idx_2 = temp__23222__auto___1;
const raw_manifests_3 = idx_2.data.manifests;
const manifests_4 = ((squint_core.truth_(Array.isArray(raw_manifests_3))) ? (raw_manifests_3) : ([]));
return ({"layout_dir": path.resolve(layout_dir), "index_sha256": idx_2.sha256, "manifests": manifests_4.map(format_manifest)});
};
};

};
var receipt_path = function (receipt_dir, name) {
if (squint_core.truth_(non_empty_QMARK_(receipt_dir))) {
return path.join(receipt_dir, name);
};

};
var load_receipt_sources = function (opts, env) {
const receipt_dir_1 = (() => {
const or_2_3 = first_non_empty(opts.receiptDir, env.LOYLY_RECEIPT_DIR);
if (squint_core.truth_(or_2_3)) {
return or_2_3} else {
return ""};

})();
const oci_file_4 = pick_first_existing([opts.ociReceipt, env.LOYLY_OCI_RECEIPT, receipt_path(receipt_dir_1, "oci.json")]);
const scores_file_5 = pick_first_existing([opts.scoresFile, env.LOYLY_SCORES_FILE, receipt_path(receipt_dir_1, "scores.json")]);
const score_input_file_6 = pick_first_existing([receipt_path(receipt_dir_1, "score-input.json")]);
const blind_review_file_7 = pick_first_existing([receipt_path(receipt_dir_1, "blind-agent-review.json"), receipt_path(receipt_dir_1, "blind-review.json")]);
return ({"oci": read_json_with_digest(oci_file_4), "scores": read_json_with_digest(scores_file_5), "score-input": read_json_with_digest(score_input_file_6), "blind-review": read_json_with_digest(blind_review_file_7), "provenance-layout": read_oci_layout_summary(first_non_empty(opts.provenanceLayout, env.LOYLY_PROVENANCE_LAYOUT)), "infra-state-layout": read_oci_layout_summary(first_non_empty(opts.infraStateLayout, env.LOYLY_INFRA_STATE_LAYOUT))});

};
var nullable = function (v) {
if (!(v == null)) {
return v} else {
return null};

};
var opt_prop = function (obj, k) {
return nullable(prop(obj, k));

};
var format_oci_section = function (oci) {
if (squint_core.truth_(oci)) {
const d_1 = oci.data;
return ({"infra_state_manifest_digest": opt_prop(d_1, "infra_state_manifest_digest"), "provenance_manifest_digest": opt_prop(d_1, "provenance_manifest_digest"), "pi_audit_sqlite_sha256": opt_prop(d_1, "pi_audit_sqlite_sha256"), "pushed": squint_core.boolean$(d_1.pushed), "image_digest": opt_prop(d_1, "image_digest"), "image": opt_prop(d_1, "image"), "infra_state_sha256": opt_prop(d_1, "infra_state_sha256"), "sha256": oci.sha256, "image_id": opt_prop(d_1, "image_id")});
};

};
var format_blind_section = function (blind_review) {
if (squint_core.truth_(blind_review)) {
const d_1 = blind_review.data;
return ({"sha256": blind_review.sha256, "verdict": opt_prop(d_1, "verdict"), "reviewer": opt_prop(d_1, "reviewer")});
};

};
var first_prop = function (objs, k) {
return nullable(squint_core.some((function (_PERCENT_1) {
return prop(_PERCENT_1, k);

}), objs));

};
var format_receipt_files = function (p__24) {
const map___1_3 = p__24;
const map___1_4 = ((squint_core.truth_(squint_core.sequential_QMARK_(map___1_3))) ? (((squint_core.truth_(squint_core.vector_QMARK_(map___1_3))) ? (map___1_3) : (squint_core.seq_to_map_for_destructuring(map___1_3)))) : (map___1_3));
const score_input_5 = squint_core.get(map___1_4, "score-input");
const scores_6 = squint_core.get(map___1_4, "scores");
const oci_7 = squint_core.get(map___1_4, "oci");
const blind_review_8 = squint_core.get(map___1_4, "blind-review");
return ({"score_input_sha256": opt_prop(score_input_5, "sha256"), "scores_sha256": opt_prop(scores_6, "sha256"), "oci_receipt_sha256": opt_prop(oci_7, "sha256"), "blind_review_sha256": opt_prop(blind_review_8, "sha256")});

};
var collect_receipt = function (options) {
const sources_3 = load_receipt_sources(((squint_core.truth_(options)) ? (options) : (({}))), process.env);
const map___1_4 = sources_3;
const map___1_5 = ((squint_core.truth_(squint_core.sequential_QMARK_(map___1_4))) ? (((squint_core.truth_(squint_core.vector_QMARK_(map___1_4))) ? (map___1_4) : (squint_core.seq_to_map_for_destructuring(map___1_4)))) : (map___1_4));
const oci_6 = squint_core.get(map___1_5, "oci");
const scores_7 = squint_core.get(map___1_5, "scores");
const score_input_8 = squint_core.get(map___1_5, "score-input");
const blind_review_9 = squint_core.get(map___1_5, "blind-review");
const provenance_layout_10 = squint_core.get(map___1_5, "provenance-layout");
const infra_state_layout_11 = squint_core.get(map___1_5, "infra-state-layout");
const oci_data_12 = prop(oci_6, "data");
const scores_data_13 = prop(scores_7, "data");
const score_in_data_14 = prop(score_input_8, "data");
const bound_QMARK__15 = squint_core.boolean$(squint_core.some(squint_core.some_QMARK_, [oci_6, scores_7, score_input_8, blind_review_9, provenance_layout_10, infra_state_layout_11]));
return ({"source_commit": first_prop([oci_data_12, score_in_data_14], "source_commit"), "schema": "loyly.allure-receipt-plugin.v1", "cycle": first_prop([oci_data_12, scores_data_13], "cycle"), "blind_review": format_blind_section(blind_review_9), "receipt_bound": bound_QMARK__15, "panel_outcome": opt_prop(oci_data_12, "panel_outcome"), "slice": opt_prop(oci_data_12, "slice"), "score": opt_prop(oci_data_12, "score"), "scores_sha256": nullable((() => {
const or_16_17 = prop(scores_7, "sha256");
if (squint_core.truth_(or_16_17)) {
return or_16_17} else {
return prop(oci_data_12, "scores_sha256")};

})()), "checklist_sha256": first_prop([oci_data_12, score_in_data_14], "checklist_sha256"), "files": format_receipt_files(sources_3), "oci": format_oci_section(oci_6), "candidate_sha256": first_prop([oci_data_12, score_in_data_14], "candidate_sha256"), "referrers": ({"provenance": nullable(provenance_layout_10), "infra_state": nullable(infra_state_layout_11)})});

};
var status_priority = ["failed", "broken", "passed"];
var overall_status = function (stats) {
const matched_1 = status_priority.find((function (st) {
return (stats[st] > 0);

}));
if (!(matched_1 == null)) {
return matched_1} else {
return "skipped"};

};
var summarize_tests = async function (store) {
const results_1 = (await store.allTestResults());
const stats_2 = ({"total": results_1.length});
const duration_3 = squint_core.atom(0);
for (let G__4 of squint_core.iterable(results_1)) {
const tr_5 = G__4;
const st_6 = (await (async () => {
const or_7_8 = first_non_empty(tr_5.status);
if (squint_core.truth_(or_7_8)) {
return or_7_8} else {
return "unknown"};

})());
(stats_2[st_6] = ((await (async () => {
const or_9_10 = stats_2[st_6];
if (squint_core.truth_(or_9_10)) {
return or_9_10} else {
return 0};

})()) + 1));
squint_core.swap_BANG_(duration_3, squint_core._PLUS_, Number((await (async () => {
const or_11_12 = tr_5.duration;
if (squint_core.truth_(or_11_12)) {
return or_11_12} else {
return 0};

})())))
};
return ({"stats": stats_2, "status": overall_status(stats_2), "duration": squint_core.deref(duration_3)});

};
var referrer_bound_QMARK_ = function (receipt, oci_key, ref_key) {
return squint_core.boolean$((() => {
const or_1_2 = non_empty_QMARK_(prop(receipt.oci, oci_key));
if (squint_core.truth_(or_1_2)) {
return or_1_2} else {
return prop(receipt.referrers, ref_key)};

})());

};
var build_receipt_checks = function (receipt) {
const checks_1 = [];
if (squint_core.truth_(non_empty_QMARK_(receipt.candidate_sha256))) {
checks_1.push(({"id": "loyly.candidate", "name": `${"Candidate "}${receipt.candidate_sha256.slice(0, 12)??''}`, "status": "passed"}))};
if (squint_core.truth_(non_empty_QMARK_(receipt.scores_sha256))) {
checks_1.push(({"id": "loyly.scores", "name": `${"Scores "}${receipt.scores_sha256.slice(0, 12)??''}`, "status": "passed"}))};
if (squint_core.truth_(referrer_bound_QMARK_(receipt, "provenance_manifest_digest", "provenance"))) {
checks_1.push(({"id": "loyly.provenance", "name": "OCI 1.1 provenance referrer bound", "status": "passed"}))};
if (squint_core.truth_(referrer_bound_QMARK_(receipt, "infra_state_manifest_digest", "infra_state"))) {
checks_1.push(({"id": "loyly.infra-state", "name": "OCI 1.1 infra-state referrer bound", "status": "passed"}))};
return checks_1;

};
class LoylyReceiptPlugin$ {
options;
receipt;
  constructor(options) {
const self__ = this;
const this$ = this;
this$.options = ((squint_core.truth_(options)) ? (options) : (({})));
this$.receipt = null  }
async done(context, store) { 
const this$ = this;
const self__ = this;const receipt_1 = collect_receipt(this$.options);
const summary_2 = (await summarize_tests(store));
const merged_3 = Object.assign(({}), receipt_1, ({"report_uuid": context.reportUuid, "report_name": context.reportName, "allure_version": context.allureVersion, "stats": summary_2.stats, "status": summary_2.status, "duration": summary_2.duration}));
this$.receipt = merged_3;
return (await context.reportFiles.addFile("loyly-receipt.json", Buffer.from(`${JSON.stringify(merged_3, null, 2)??''}${"\n"}`, "utf8")));

}
async info(_context, store) { 
const this$ = this;
const self__ = this;const summary_4 = (await summarize_tests(store));
const receipt_5 = (await (async () => {
const or_6_7 = this$.receipt;
if (squint_core.truth_(or_6_7)) {
return or_6_7} else {
return collect_receipt(this$.options)};

})());
return ({"name": (await (async () => {
const or_8_9 = first_non_empty(this$.options.name);
if (squint_core.truth_(or_8_9)) {
return or_8_9} else {
return "Löyly cycle receipt"};

})()), "stats": summary_4.stats, "status": summary_4.status, "duration": summary_4.duration, "checks": build_receipt_checks(receipt_5), "meta": receipt_5});

}};
var LoylyReceiptPlugin = LoylyReceiptPlugin$;
var default$ = LoylyReceiptPlugin;

export { LoylyReceiptPlugin }
export default default$
