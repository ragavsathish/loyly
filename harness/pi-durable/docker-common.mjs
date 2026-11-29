import * as squint_core from 'squint-cljs/core.js';
import { DEFAULT_MAX_BYTES, formatSize, truncateHead, truncateLine } from '@earendil-works/pi-coding-agent';
import { existsSync, readFileSync } from 'node:fs';
import { availableParallelism } from 'node:os';
import * as path from 'node:path';
var trimmed = function (v) {
if (squint_core.string_QMARK_(v)) {
return v.trim()} else {
return ""};

};
var non_empty_QMARK_ = function (v) {
return (trimmed(v).length > 0);

};
var inspectGuestManifest = function (manifest_dir) {
const dir_1 = trimmed(manifest_dir);
if (!(dir_1.length > 0)) {
return ({"hasOciImage": false, "hasGondolinAssets": false})} else {
const manifest_path_2 = path.join(dir_1, "manifest.json");
if (squint_core.not(existsSync(manifest_path_2))) {
return ({"hasOciImage": false, "hasGondolinAssets": false})} else {
try{
const parsed_3 = JSON.parse(readFileSync(manifest_path_2, "utf8"));
const cfg_img_4 = ((squint_core.truth_(((squint_core.truth_(parsed_3)) ? ((() => {
const and_5_6 = parsed_3.config;
if (squint_core.truth_(and_5_6)) {
return parsed_3.config.oci} else {
return and_5_6};

})()) : (parsed_3)))) ? (trimmed(parsed_3.config.oci.image)) : (null));
const top_img_7 = ((squint_core.truth_(((squint_core.truth_(parsed_3)) ? (parsed_3.oci) : (parsed_3)))) ? (trimmed(parsed_3.oci.image)) : (null));
const img_8 = ((squint_core.truth_(((squint_core.truth_(cfg_img_4)) ? ((cfg_img_4.length > 0)) : (cfg_img_4)))) ? (cfg_img_4) : (((squint_core.truth_(((squint_core.truth_(top_img_7)) ? ((top_img_7.length > 0)) : (top_img_7)))) ? (top_img_7) : (""))));
const assets_9 = ((squint_core.truth_(parsed_3)) ? (parsed_3.assets) : (null));
const has_assets_QMARK__10 = squint_core.boolean$(((squint_core.truth_(assets_9)) ? (((("object" === (typeof assets_9))) && ((Object.keys(assets_9).length > 0)))) : (assets_9)));
const out_11 = ({"hasOciImage": (img_8.length > 0), "hasGondolinAssets": has_assets_QMARK__10});
if ((img_8.length > 0)) {
(out_11["ociImage"] = img_8)};
return out_11;
}
catch(__12){
return ({"hasOciImage": false, "hasGondolinAssets": false});
}
};
};

};
var readManifestOciImage = function (manifest_dir) {
return inspectGuestManifest(manifest_dir).ociImage;

};
var resolveGuestUser = function (explicit) {
const t_1 = trimmed(explicit);
if ((t_1.length > 0)) {
return t_1} else {
if (((("function" === (typeof process.getuid))) && (("function" === (typeof process.getgid))))) {
return `${process.getuid()??''}${":"}${process.getgid()??''}`} else {
return "root"}};

};
var isRootUser = function (user) {
if (("root" === user)) {
return true} else {
if (("0" === user)) {
return true} else {
return `${user??''}`.startsWith("0:")}};

};
var tag_non_alnum_re = (new RegExp("[^a-z0-9_.-]+", "g"));
var tag_edge_re = (new RegExp("^[^a-z0-9]+|[^a-z0-9]+$", "g"));
var safeContainerTag = function (raw, max_len, fallback) {
const clean_1 = `${raw??''}`.toLowerCase().replace(tag_non_alnum_re, "-").replace(tag_edge_re, "").slice(0, max_len);
if ((clean_1.length > 0)) {
return clean_1} else {
return fallback};

};
var mem_re = (new RegExp("^[1-9]\\d*[KMGT]?$", "i"));
var mem_parse_re = (new RegExp("^([1-9]\\d*)([kmgt])?$", "i"));
var pos_int_re = /^[1-9]\d*$/;
var cap_re = /^[A-Z][A-Z0-9_]*$/;
var parseDockerResources = function (opts) {
const host_cpus_1 = Math.max(1, availableParallelism());
const prefix_2 = opts.prefix;
const mem_in_3 = trimmed(opts.memory);
const memory_4 = (((mem_in_3.length > 0)) ? (mem_in_3) : (opts.defaultMemory));
const cpus_in_5 = trimmed(opts.cpus);
const cpus_raw_6 = (((cpus_in_5.length > 0)) ? (cpus_in_5) : (`${Math.min(opts.defaultCpus, host_cpus_1)??''}`));
const pids_in_7 = trimmed(opts.pidsLimit);
const pids_limit_8 = (((pids_in_7.length > 0)) ? (pids_in_7) : ("512"));
if (squint_core.truth_(mem_re.test(memory_4))) {
} else {
throw (new Error(`${prefix_2??''}${": invalid memory limit "}${memory_4??''}`))};
if (squint_core.truth_(pos_int_re.test(cpus_raw_6))) {
} else {
throw (new Error(`${prefix_2??''}${": invalid CPU limit "}${cpus_raw_6??''}`))};
if (squint_core.truth_(pos_int_re.test(pids_limit_8))) {
} else {
throw (new Error(`${prefix_2??''}${": invalid pids limit "}${pids_limit_8??''}`))};
return ({"memory": memory_4.toLowerCase(), "cpus": `${Math.min(Number(cpus_raw_6), host_cpus_1)??''}`, "pidsLimit": pids_limit_8});

};
var mem_units = ({"k": 1024, "m": (1024 * 1024), "g": (1024 * 1024 * 1024), "t": (1024 * 1024 * 1024 * 1024)});
var parseMemoryBytes = function (spec) {
const m_1 = mem_parse_re.exec(trimmed(spec));
if (squint_core.truth_(m_1)) {
} else {
throw (new Error(`${"invalid memory limit: "}${spec??''}`))};
const unit_2 = m_1[2];
const mult_3 = ((squint_core.truth_(unit_2)) ? ((() => {
const or_4_5 = mem_units[unit_2.toLowerCase()];
if (squint_core.truth_(or_4_5)) {
return or_4_5} else {
return 1};

})()) : (1));
return (Number(m_1[1]) * mult_3);

};
var parseDockerCapAdd = function (raw) {
const t_1 = trimmed(raw);
if (!(t_1.length > 0)) {
return []} else {
const out_2 = [];
for (let G__3 of squint_core.iterable(t_1.split(","))) {
const part_4 = G__3;
const c_5 = part_4.trim().toUpperCase();
if ((c_5.length > 0)) {
if (squint_core.truth_(cap_re.test(c_5))) {
} else {
throw (new Error(`${"docker: invalid capability name: "}${c_5??''}`))};
out_2.push(c_5)}
};
return out_2;
};

};
var dockerHardeningArgs = function (opts) {
const cap_drop_1 = ((!(opts.capDrop == null)) ? (opts.capDrop) : ("ALL"));
const root_QMARK__2 = isRootUser(opts.user);
const extra_caps_3 = (new Set((() => {
const or_4_5 = opts.capAdd;
if (squint_core.truth_(or_4_5)) {
return or_4_5} else {
return []};

})()));
if (squint_core.truth_(((squint_core.truth_(root_QMARK__2)) ? ((() => {
const and_6_7 = non_empty_QMARK_(cap_drop_1);
if (squint_core.truth_(and_6_7)) {
return ("ALL" === cap_drop_1.toUpperCase())} else {
return and_6_7};

})()) : (root_QMARK__2)))) {
extra_caps_3.add("DAC_OVERRIDE");
extra_caps_3.add("FOWNER");
extra_caps_3.add("CHOWN")};
const args_8 = ["run", "--rm"];
if (squint_core.truth_(opts.interactive)) {
args_8.push("-i")};
args_8.push("--init", "--name", opts.containerName, "--network", opts.network, "--memory", opts.memory, "--cpus", opts.cpus, "--pids-limit", opts.pidsLimit, "--security-opt", "no-new-privileges:true", "--user", opts.user);
if (squint_core.truth_(non_empty_QMARK_(opts.workdir))) {
args_8.push("--workdir", opts.workdir)};
if (squint_core.truth_((() => {
const and_9_10 = non_empty_QMARK_(cap_drop_1);
if (squint_core.truth_(and_9_10)) {
return !("none" === cap_drop_1.toLowerCase())} else {
return and_9_10};

})())) {
args_8.push("--cap-drop", cap_drop_1)};
for (let G__11 of squint_core.iterable(extra_caps_3)) {
const cap_12 = G__11;
args_8.push("--cap-add", cap_12)
};
if (squint_core.truth_(opts.readOnlyRoot)) {
args_8.push("--read-only", "--tmpfs", "/tmp:rw,exec,size=256m")};
return args_8;

};
var must = function (result, fallback_msg) {
if (squint_core.truth_(result.ok)) {
} else {
const err_1 = result.error;
const msg_2 = ((squint_core.truth_(err_1)) ? (err_1.message) : (null));
throw (new Error(((!(msg_2 == null)) ? (msg_2) : (((squint_core.truth_(fallback_msg)) ? (fallback_msg) : ("env error"))))))};
return result.value;

};
var matchesToolGlob = function (relative_path, pattern) {
if (squint_core.truth_(pattern.includes("/"))) {
const or_1_2 = path.posix.matchesGlob(relative_path, pattern);
if (squint_core.truth_(or_1_2)) {
return or_1_2} else {
return path.posix.matchesGlob(relative_path, `${"**/"}${pattern??''}`)};
} else {
return path.posix.matchesGlob(path.posix.basename(relative_path), pattern)};

};
var listRemoteFiles = async function (env, root, context, exclude) {
if (squint_core.truth_(env.listFiles)) {
} else {
throw (new Error("the environment cannot list files"))};
const ex_1 = ((squint_core.truth_(exclude)) ? (exclude) : (["node_modules"]));
const listing_2 = must((await env.listFiles(root, ({"exclude": ex_1}), context)), "listFiles failed");
const out_3 = [];
for (let G__4 of squint_core.iterable(listing_2.entries)) {
const entry_5 = G__4;
if (("file" === entry_5.kind)) {
out_3.push(entry_5.path)}
};
return out_3;

};
var createRemoteLsOps = function (env, context, resolve_path) {
const res_fn_1 = ((squint_core.truth_(resolve_path)) ? (resolve_path) : ((function (p) {
return p;

})));
return ({"exists": (async function (p) {
return must((await env.exists(res_fn_1(p), context)), "exists failed");

}), "stat": (async function (p) {
const info_2 = must((await env.fileInfo(res_fn_1(p), context)), "fileInfo failed");
return ({"isDirectory": (function () {
return ("directory" === info_2.kind);

})});

}), "readdir": (async function (p) {
const entries_3 = must((await env.listDir(res_fn_1(p), context)), "listDir failed");
return entries_3.map((function (entry) {
return entry.name;

}));

})});

};
var createRemoteFindOps = function (env, context, resolve_path, exclude) {
const res_fn_1 = ((squint_core.truth_(resolve_path)) ? (resolve_path) : ((function (p) {
return p;

})));
const ex_2 = ((squint_core.truth_(exclude)) ? (exclude) : (["node_modules"]));
const ls_3 = createRemoteLsOps(env, context, res_fn_1);
return ({"exists": ls_3.exists, "glob": (async function (pattern, cwd, options) {
const guest_cwd_4 = res_fn_1(cwd);
const results_5 = [];
const files_6 = (await listRemoteFiles(env, guest_cwd_4, context, ex_2));
const lim_7 = options.limit;
for (let G__8 of squint_core.iterable(files_6)) {
const relative_9 = G__8;
if (squint_core.truth_((((results_5.length < lim_7)) && (matchesToolGlob(relative_9, pattern))))) {
results_5.push(path.posix.join(guest_cwd_4, relative_9))}
};
return results_5;

})});

};
var crlf_re = (new RegExp("\\r\\n", "g"));
var cr_re = (new RegExp("\\r", "g"));
var executeRemoteGrep = async function (env, root, params, context, exclude) {
const ex_1 = ((squint_core.truth_(exclude)) ? (exclude) : (["node_modules"]));
const info_2 = must((await env.fileInfo(root, context)), "fileInfo failed");
const root_is_dir_QMARK__3 = ("directory" === info_2.kind);
const files_4 = ((root_is_dir_QMARK__3) ? ((await listRemoteFiles(env, root, context, ex_1))) : ([path.posix.basename(root)]));
const base_5 = ((root_is_dir_QMARK__3) ? (root) : (path.posix.dirname(root)));
const ignore_case_QMARK__6 = squint_core.boolean$(params.ignoreCase);
const pattern_7 = params.pattern;
const needle_8 = ((ignore_case_QMARK__6) ? (pattern_7.toLowerCase()) : (pattern_7));
const regex_9 = ((squint_core.truth_(params.literal)) ? (null) : (((ignore_case_QMARK__6) ? ((new RegExp(pattern_7, "i"))) : ((new RegExp(pattern_7))))));
const matches_line_QMARK__10 = (function (line) {
if (squint_core.truth_(regex_9)) {
return regex_9.test(line)} else {
return ((ignore_case_QMARK__6) ? (line.toLowerCase()) : (line)).includes(needle_8)};

});
const ctx_lines_11 = ((squint_core.truth_((await (async () => {
const and_12_13 = params.context;
if (squint_core.truth_(and_12_13)) {
return (params.context > 0)} else {
return and_12_13};

})()))) ? (params.context) : (0));
const limit_14 = Math.max(1, ((!(params.limit == null)) ? (params.limit) : (100)));
const out_15 = [];
const details_16 = ({});
const state_17 = ({"matches": 0, "limit-reached": false, "lines-truncated": false});
for (let G__18 of squint_core.iterable(files_4)) {
const relative_19 = G__18;
if (squint_core.truth_((((state_17.matches < limit_14)) && (((squint_core.not(non_empty_QMARK_(params.glob))) || (matchesToolGlob(relative_19, params.glob))))))) {
const text_20 = (await env.readTextFile(path.posix.join(base_5, relative_19), context));
if (squint_core.truth_(text_20.ok)) {
const lines_21 = text_20.value.replace(crlf_re, "\n").replace(cr_re, "\n").split("\n");
const n_22 = lines_21.length;
let i_23 = 0;
while(true){
if ((((i_23 < n_22)) && ((state_17.matches < limit_14)))) {
const sig_24 = ((squint_core.truth_(context)) ? (context.abortSignal) : (null));
if (squint_core.truth_(((squint_core.truth_(sig_24)) ? (sig_24.aborted) : (sig_24)))) {
throw (new Error("Operation aborted"))};
const cur_25 = (await (async () => {
const or_26_27 = lines_21[i_23];
if (squint_core.truth_(or_26_27)) {
return or_26_27} else {
return ""};

})());
if (squint_core.truth_(matches_line_QMARK__10(cur_25))) {
(state_17["matches"] = (state_17.matches + 1));
const start_idx_28 = Math.max(0, (i_23 - ctx_lines_11));
const end_idx_29 = Math.min((n_22 - 1), (i_23 + ctx_lines_11));
let j_30 = start_idx_28;
while(true){
if ((j_30 <= end_idx_29)) {
const raw_line_31 = (await (async () => {
const or_32_33 = lines_21[j_30];
if (squint_core.truth_(or_32_33)) {
return or_32_33} else {
return ""};

})()).replace(cr_re, "");
const tr_34 = truncateLine(raw_line_31);
const sep_35 = (((j_30 === i_23)) ? (":") : ("-"));
if (squint_core.truth_(tr_34.wasTruncated)) {
(state_17["lines-truncated"] = true)};
out_15.push(`${relative_19??''}${sep_35??''}${(j_30 + 1)}${sep_35??''}${" "}${tr_34.text??''}`);
let G__36 = (j_30 + 1);
j_30 = G__36;
continue;
};break;
}
;
if ((state_17.matches >= limit_14)) {
(state_17["limit-reached"] = true)}};
let G__37 = (i_23 + 1);
i_23 = G__37;
continue;
};break;
}
}}
};
if ((state_17.matches === 0)) {
return ({"content": [({"type": "text", "text": "No matches found"})], "details": null})} else {
const truncation_38 = truncateHead(out_15.join("\n"), ({"maxLines": Number.MAX_SAFE_INTEGER}));
const notices_39 = [];
if (squint_core.truth_(state_17.limit_reached)) {
(details_16["matchLimitReached"] = limit_14);
notices_39.push(`${limit_14??''}${" matches limit reached"}`)};
if (squint_core.truth_(state_17.lines_truncated)) {
(details_16["linesTruncated"] = true);
notices_39.push("long lines truncated")};
if (squint_core.truth_(truncation_38.truncated)) {
(details_16["truncation"] = truncation_38);
notices_39.push(`${formatSize(DEFAULT_MAX_BYTES)??''}${" limit reached"}`)};
const body_40 = (((notices_39.length > 0)) ? (`${truncation_38.content??''}${"\n\n["}${notices_39.join(". ")??''}${"]"}`) : (truncation_38.content));
return ({"content": [({"type": "text", "text": body_40})], "details": (((Object.keys(details_16).length > 0)) ? (details_16) : (null))});
};

};

export { readManifestOciImage, createRemoteLsOps, resolveGuestUser, executeRemoteGrep, safeContainerTag, parseMemoryBytes, listRemoteFiles, must, createRemoteFindOps, dockerHardeningArgs, matchesToolGlob, isRootUser, inspectGuestManifest, parseDockerResources, parseDockerCapAdd }
