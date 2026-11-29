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
const impl14_1 = (function (xs) {
return squint_core.some((function (_PERCENT_1) {
if (squint_core.truth_(non_empty_QMARK_(_PERCENT_1))) {
return _PERCENT_1;
};

}), xs);

});
const f12 = (function (...rest13) {
const self__23132__auto___2 = this;
return impl14_1.call(self__23132__auto___2, (((rest13.length === 0)) ? (null) : (rest13)));

});
(f12["squint$lang$variadic"] = impl14_1);
return f12;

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
var read_oci_layout_summary = function (layout_dir) {
if (squint_core.truth_(non_empty_QMARK_(layout_dir))) {
const temp__23222__auto___1 = read_json_with_digest(path.join(layout_dir, "index.json"));
if (squint_core.truth_(temp__23222__auto___1)) {
const idx_2 = temp__23222__auto___1;
const raw_manifests_3 = idx_2.data.manifests;
const manifests_4 = ((squint_core.truth_(Array.isArray(raw_manifests_3))) ? (raw_manifests_3) : ([]));
return ({"layout_dir": path.resolve(layout_dir), "index_sha256": idx_2.sha256, "manifests": manifests_4.map((function (m) {
return ({"digest": (() => {
const or_5_6 = m.digest;
if (squint_core.truth_(or_5_6)) {
return or_5_6} else {
return null};

})(), "mediaType": (() => {
const or_7_8 = m.mediaType;
if (squint_core.truth_(or_7_8)) {
return or_7_8} else {
return null};

})(), "artifactType": (() => {
const or_9_10 = m.artifactType;
if (squint_core.truth_(or_9_10)) {
return or_9_10} else {
return null};

})(), "size": ((!(m.size == null)) ? (m.size) : (null)), "annotations": (() => {
const or_11_12 = m.annotations;
if (squint_core.truth_(or_11_12)) {
return or_11_12} else {
return ({})};

})()});

}))});
};
};

};
var collect_receipt = function (options) {
const opts_1 = ((squint_core.truth_(options)) ? (options) : (({})));
const env_2 = process.env;
const receipt_dir_3 = (() => {
const or_4_5 = first_non_empty(opts_1.receiptDir, env_2.LOYLY_RECEIPT_DIR);
if (squint_core.truth_(or_4_5)) {
return or_4_5} else {
return ""};

})();
const oci_file_6 = pick_first_existing([opts_1.ociReceipt, env_2.LOYLY_OCI_RECEIPT, ((squint_core.truth_(non_empty_QMARK_(receipt_dir_3))) ? (path.join(receipt_dir_3, "oci.json")) : (null))]);
const scores_file_7 = pick_first_existing([opts_1.scoresFile, env_2.LOYLY_SCORES_FILE, ((squint_core.truth_(non_empty_QMARK_(receipt_dir_3))) ? (path.join(receipt_dir_3, "scores.json")) : (null))]);
const score_input_file_8 = pick_first_existing([((squint_core.truth_(non_empty_QMARK_(receipt_dir_3))) ? (path.join(receipt_dir_3, "score-input.json")) : (null))]);
const blind_review_file_9 = pick_first_existing([((squint_core.truth_(non_empty_QMARK_(receipt_dir_3))) ? (path.join(receipt_dir_3, "blind-agent-review.json")) : (null)), ((squint_core.truth_(non_empty_QMARK_(receipt_dir_3))) ? (path.join(receipt_dir_3, "blind-review.json")) : (null))]);
const oci_10 = read_json_with_digest(oci_file_6);
const scores_11 = read_json_with_digest(scores_file_7);
const score_input_12 = read_json_with_digest(score_input_file_8);
const blind_review_13 = read_json_with_digest(blind_review_file_9);
const provenance_layout_14 = read_oci_layout_summary(first_non_empty(opts_1.provenanceLayout, env_2.LOYLY_PROVENANCE_LAYOUT));
const infra_state_layout_15 = read_oci_layout_summary(first_non_empty(opts_1.infraStateLayout, env_2.LOYLY_INFRA_STATE_LAYOUT));
const oci_data_16 = ((squint_core.truth_(oci_10)) ? (oci_10.data) : (null));
const scores_data_17 = ((squint_core.truth_(scores_11)) ? (scores_11.data) : (null));
const score_in_data_18 = ((squint_core.truth_(score_input_12)) ? (score_input_12.data) : (null));
const blind_data_19 = ((squint_core.truth_(blind_review_13)) ? (blind_review_13.data) : (null));
const bound_QMARK__20 = squint_core.boolean$(((squint_core.truth_(oci_10)) ? (oci_10) : (((squint_core.truth_(scores_11)) ? (scores_11) : (((squint_core.truth_(score_input_12)) ? (score_input_12) : (((squint_core.truth_(blind_review_13)) ? (blind_review_13) : (((squint_core.truth_(provenance_layout_14)) ? (provenance_layout_14) : (infra_state_layout_15)))))))))));
return ({"source_commit": (() => {
const or_21_22 = ((squint_core.truth_(oci_data_16)) ? (oci_data_16.source_commit) : (null));
if (squint_core.truth_(or_21_22)) {
return or_21_22} else {
const or_23_24 = ((squint_core.truth_(score_in_data_18)) ? (score_in_data_18.source_commit) : (null));
if (squint_core.truth_(or_23_24)) {
return or_23_24} else {
return null};
};

})(), "schema": "loyly.allure-receipt-plugin.v1", "cycle": (() => {
const or_25_26 = ((squint_core.truth_(oci_data_16)) ? (oci_data_16.cycle) : (null));
if (squint_core.truth_(or_25_26)) {
return or_25_26} else {
const or_27_28 = ((squint_core.truth_(scores_data_17)) ? (scores_data_17.cycle) : (null));
if (squint_core.truth_(or_27_28)) {
return or_27_28} else {
return null};
};

})(), "blind_review": ((squint_core.truth_(blind_review_13)) ? (({"sha256": blind_review_13.sha256, "verdict": (() => {
const or_29_30 = blind_data_19.verdict;
if (squint_core.truth_(or_29_30)) {
return or_29_30} else {
return null};

})(), "reviewer": (() => {
const or_31_32 = blind_data_19.reviewer;
if (squint_core.truth_(or_31_32)) {
return or_31_32} else {
return null};

})()})) : (null)), "receipt_bound": bound_QMARK__20, "panel_outcome": (() => {
const or_33_34 = ((squint_core.truth_(oci_data_16)) ? (oci_data_16.panel_outcome) : (null));
if (squint_core.truth_(or_33_34)) {
return or_33_34} else {
return null};

})(), "slice": (() => {
const or_35_36 = ((squint_core.truth_(oci_data_16)) ? (oci_data_16.slice) : (null));
if (squint_core.truth_(or_35_36)) {
return or_35_36} else {
return null};

})(), "score": (() => {
const or_37_38 = ((squint_core.truth_(oci_data_16)) ? (oci_data_16.score) : (null));
if (squint_core.truth_(or_37_38)) {
return or_37_38} else {
return null};

})(), "scores_sha256": (() => {
const or_39_40 = ((squint_core.truth_(scores_11)) ? (scores_11.sha256) : (null));
if (squint_core.truth_(or_39_40)) {
return or_39_40} else {
const or_41_42 = ((squint_core.truth_(oci_data_16)) ? (oci_data_16.scores_sha256) : (null));
if (squint_core.truth_(or_41_42)) {
return or_41_42} else {
return null};
};

})(), "checklist_sha256": (() => {
const or_43_44 = ((squint_core.truth_(oci_data_16)) ? (oci_data_16.checklist_sha256) : (null));
if (squint_core.truth_(or_43_44)) {
return or_43_44} else {
const or_45_46 = ((squint_core.truth_(score_in_data_18)) ? (score_in_data_18.checklist_sha256) : (null));
if (squint_core.truth_(or_45_46)) {
return or_45_46} else {
return null};
};

})(), "files": ({"score_input_sha256": (() => {
const or_47_48 = ((squint_core.truth_(score_input_12)) ? (score_input_12.sha256) : (null));
if (squint_core.truth_(or_47_48)) {
return or_47_48} else {
return null};

})(), "scores_sha256": (() => {
const or_49_50 = ((squint_core.truth_(scores_11)) ? (scores_11.sha256) : (null));
if (squint_core.truth_(or_49_50)) {
return or_49_50} else {
return null};

})(), "oci_receipt_sha256": (() => {
const or_51_52 = ((squint_core.truth_(oci_10)) ? (oci_10.sha256) : (null));
if (squint_core.truth_(or_51_52)) {
return or_51_52} else {
return null};

})(), "blind_review_sha256": (() => {
const or_53_54 = ((squint_core.truth_(blind_review_13)) ? (blind_review_13.sha256) : (null));
if (squint_core.truth_(or_53_54)) {
return or_53_54} else {
return null};

})()}), "oci": ((squint_core.truth_(oci_10)) ? (({"infra_state_manifest_digest": (() => {
const or_55_56 = oci_data_16.infra_state_manifest_digest;
if (squint_core.truth_(or_55_56)) {
return or_55_56} else {
return null};

})(), "provenance_manifest_digest": (() => {
const or_57_58 = oci_data_16.provenance_manifest_digest;
if (squint_core.truth_(or_57_58)) {
return or_57_58} else {
return null};

})(), "pi_audit_sqlite_sha256": (() => {
const or_59_60 = oci_data_16.pi_audit_sqlite_sha256;
if (squint_core.truth_(or_59_60)) {
return or_59_60} else {
return null};

})(), "pushed": squint_core.boolean$(oci_data_16.pushed), "image_digest": (() => {
const or_61_62 = oci_data_16.image_digest;
if (squint_core.truth_(or_61_62)) {
return or_61_62} else {
return null};

})(), "image": (() => {
const or_63_64 = oci_data_16.image;
if (squint_core.truth_(or_63_64)) {
return or_63_64} else {
return null};

})(), "infra_state_sha256": (() => {
const or_65_66 = oci_data_16.infra_state_sha256;
if (squint_core.truth_(or_65_66)) {
return or_65_66} else {
return null};

})(), "sha256": oci_10.sha256, "image_id": (() => {
const or_67_68 = oci_data_16.image_id;
if (squint_core.truth_(or_67_68)) {
return or_67_68} else {
return null};

})()})) : (null)), "candidate_sha256": (() => {
const or_69_70 = ((squint_core.truth_(oci_data_16)) ? (oci_data_16.candidate_sha256) : (null));
if (squint_core.truth_(or_69_70)) {
return or_69_70} else {
const or_71_72 = ((squint_core.truth_(score_in_data_18)) ? (score_in_data_18.candidate_sha256) : (null));
if (squint_core.truth_(or_71_72)) {
return or_71_72} else {
return null};
};

})(), "referrers": ({"provenance": ((squint_core.truth_(provenance_layout_14)) ? (provenance_layout_14) : (null)), "infra_state": ((squint_core.truth_(infra_state_layout_15)) ? (infra_state_layout_15) : (null))})});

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
const status_13 = ((((await (async () => {
const or_14_15 = stats_2["failed"];
if (squint_core.truth_(or_14_15)) {
return or_14_15} else {
return 0};

})()) > 0)) ? ("failed") : (((((await (async () => {
const or_16_17 = stats_2["broken"];
if (squint_core.truth_(or_16_17)) {
return or_16_17} else {
return 0};

})()) > 0)) ? ("broken") : (((((await (async () => {
const or_18_19 = stats_2["passed"];
if (squint_core.truth_(or_18_19)) {
return or_18_19} else {
return 0};

})()) > 0)) ? ("passed") : ("skipped"))))));
return ({"stats": stats_2, "status": status_13, "duration": squint_core.deref(duration_3)});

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
const checks_8 = [];
if (squint_core.truth_(non_empty_QMARK_(receipt_5.candidate_sha256))) {
checks_8.push(({"id": "loyly.candidate", "name": `${"Candidate "}${receipt_5.candidate_sha256.slice(0, 12)??''}`, "status": "passed"}))};
if (squint_core.truth_(non_empty_QMARK_(receipt_5.scores_sha256))) {
checks_8.push(({"id": "loyly.scores", "name": `${"Scores "}${receipt_5.scores_sha256.slice(0, 12)??''}`, "status": "passed"}))};
if (squint_core.truth_((await (async () => {
const or_11_12 = (await (async () => {
const and_9_10 = receipt_5.oci;
if (squint_core.truth_(and_9_10)) {
return non_empty_QMARK_(receipt_5.oci.provenance_manifest_digest)} else {
return and_9_10};

})());
if (squint_core.truth_(or_11_12)) {
return or_11_12} else {
const and_13_14 = receipt_5.referrers;
if (squint_core.truth_(and_13_14)) {
return receipt_5.referrers.provenance} else {
return and_13_14};
};

})()))) {
checks_8.push(({"id": "loyly.provenance", "name": "OCI 1.1 provenance referrer bound", "status": "passed"}))};
if (squint_core.truth_((await (async () => {
const or_17_18 = (await (async () => {
const and_15_16 = receipt_5.oci;
if (squint_core.truth_(and_15_16)) {
return non_empty_QMARK_(receipt_5.oci.infra_state_manifest_digest)} else {
return and_15_16};

})());
if (squint_core.truth_(or_17_18)) {
return or_17_18} else {
const and_19_20 = receipt_5.referrers;
if (squint_core.truth_(and_19_20)) {
return receipt_5.referrers.infra_state} else {
return and_19_20};
};

})()))) {
checks_8.push(({"id": "loyly.infra-state", "name": "OCI 1.1 infra-state referrer bound", "status": "passed"}))};
return ({"name": (await (async () => {
const or_21_22 = first_non_empty(this$.options.name);
if (squint_core.truth_(or_21_22)) {
return or_21_22} else {
return "Löyly cycle receipt"};

})()), "stats": summary_4.stats, "status": summary_4.status, "duration": summary_4.duration, "checks": checks_8, "meta": receipt_5});

}};
var LoylyReceiptPlugin = LoylyReceiptPlugin$;
var default$ = LoylyReceiptPlugin;

export { LoylyReceiptPlugin }
export default default$
