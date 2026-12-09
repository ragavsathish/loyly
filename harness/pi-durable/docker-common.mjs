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
var assert_BANG_ = function (ok_QMARK_, msg) {
if (squint_core.truth_(ok_QMARK_)) {
return null} else {
throw (new Error(msg));
};

};
var empty_manifest_info = ({"hasOciImage": false, "hasGondolinAssets": false});
var extract_manifest_image = function (parsed) {
const cfg_img_1 = ((squint_core.truth_(((squint_core.truth_(parsed)) ? ((() => {
const and_2_3 = parsed.config;
if (squint_core.truth_(and_2_3)) {
return parsed.config.oci} else {
return and_2_3};

})()) : (parsed)))) ? (trimmed(parsed.config.oci.image)) : (null));
const top_img_4 = ((squint_core.truth_(((squint_core.truth_(parsed)) ? (parsed.oci) : (parsed)))) ? (trimmed(parsed.oci.image)) : (null));
if (squint_core.truth_(non_empty_QMARK_(cfg_img_1))) {
return cfg_img_1} else {
if (squint_core.truth_(non_empty_QMARK_(top_img_4))) {
return top_img_4} else {
return ""}};

};
var manifest_has_assets_QMARK_ = function (parsed) {
const assets_1 = ((squint_core.truth_(parsed)) ? (parsed.assets) : (null));
return squint_core.boolean$(((squint_core.truth_(assets_1)) ? (((("object" === (typeof assets_1))) && ((Object.keys(assets_1).length > 0)))) : (assets_1)));

};
var parse_manifest_file = function (manifest_path) {
try{
const parsed_1 = JSON.parse(readFileSync(manifest_path, "utf8"));
const img_2 = extract_manifest_image(parsed_1);
const out_3 = ({"hasOciImage": non_empty_QMARK_(img_2), "hasGondolinAssets": manifest_has_assets_QMARK_(parsed_1)});
if (squint_core.truth_(non_empty_QMARK_(img_2))) {
(out_3["ociImage"] = img_2)};
return out_3;
}
catch(__4){
return empty_manifest_info;
}
;

};
var inspectGuestManifest = function (manifest_dir) {
const dir_1 = trimmed(manifest_dir);
const manifest_path_2 = (((dir_1.length > 0)) ? (path.join(dir_1, "manifest.json")) : (null));
if (squint_core.truth_(((squint_core.truth_(manifest_path_2)) ? (existsSync(manifest_path_2)) : (manifest_path_2)))) {
return parse_manifest_file(manifest_path_2)} else {
return empty_manifest_info};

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
var trimmed_or = function (v, fallback) {
const t_1 = trimmed(v);
if ((t_1.length > 0)) {
return t_1} else {
return fallback};

};
var parseDockerResources = function (opts) {
const host_cpus_1 = Math.max(1, availableParallelism());
const prefix_2 = opts.prefix;
const memory_3 = trimmed_or(opts.memory, opts.defaultMemory);
const cpus_raw_4 = trimmed_or(opts.cpus, `${Math.min(opts.defaultCpus, host_cpus_1)??''}`);
const pids_limit_5 = trimmed_or(opts.pidsLimit, "512");
assert_BANG_(mem_re.test(memory_3), `${prefix_2??''}${": invalid memory limit "}${memory_3??''}`);
assert_BANG_(pos_int_re.test(cpus_raw_4), `${prefix_2??''}${": invalid CPU limit "}${cpus_raw_4??''}`);
assert_BANG_(pos_int_re.test(pids_limit_5), `${prefix_2??''}${": invalid pids limit "}${pids_limit_5??''}`);
return ({"memory": memory_3.toLowerCase(), "cpus": `${Math.min(Number(cpus_raw_4), host_cpus_1)??''}`, "pidsLimit": pids_limit_5});

};
var mem_units = ({"k": 1024, "m": (1024 * 1024), "g": (1024 * 1024 * 1024), "t": (1024 * 1024 * 1024 * 1024)});
var parseMemoryBytes = function (spec) {
const m_1 = mem_parse_re.exec(trimmed(spec));
assert_BANG_(!(m_1 == null), `${"invalid memory limit: "}${spec??''}`);
const unit_2 = m_1[2];
const mult_3 = ((squint_core.truth_(unit_2)) ? ((() => {
const or_4_5 = mem_units[unit_2.toLowerCase()];
if (squint_core.truth_(or_4_5)) {
return or_4_5} else {
return 1};

})()) : (1));
return (Number(m_1[1]) * mult_3);

};
var parse_cap_token = function (part) {
const c_1 = part.trim().toUpperCase();
if ((c_1.length > 0)) {
assert_BANG_(cap_re.test(c_1), `${"docker: invalid capability name: "}${c_1??''}`);
return c_1;
};

};
var parseDockerCapAdd = function (raw) {
const t_1 = trimmed(raw);
if (!(t_1.length > 0)) {
return []} else {
return t_1.split(",").map(parse_cap_token).filter(squint_core.some_QMARK_)};

};
var resolve_extra_caps = function (opts, cap_drop) {
const extra_caps_1 = (new Set((() => {
const or_2_3 = opts.capAdd;
if (squint_core.truth_(or_2_3)) {
return or_2_3} else {
return []};

})()));
if (squint_core.truth_((() => {
const and_4_5 = isRootUser(opts.user);
if (squint_core.truth_(and_4_5)) {
const and_6_7 = non_empty_QMARK_(cap_drop);
if (squint_core.truth_(and_6_7)) {
return ("ALL" === cap_drop.toUpperCase())} else {
return and_6_7};
} else {
return and_4_5};

})())) {
extra_caps_1.add("DAC_OVERRIDE");
extra_caps_1.add("FOWNER");
extra_caps_1.add("CHOWN")};
return extra_caps_1;

};
var append_cap_args_BANG_ = function (args, opts) {
const cap_drop_1 = ((!(opts.capDrop == null)) ? (opts.capDrop) : ("ALL"));
if (squint_core.truth_((() => {
const and_2_3 = non_empty_QMARK_(cap_drop_1);
if (squint_core.truth_(and_2_3)) {
return !("none" === cap_drop_1.toLowerCase())} else {
return and_2_3};

})())) {
args.push("--cap-drop", cap_drop_1)};
for (let G__4 of squint_core.iterable(resolve_extra_caps(opts, cap_drop_1))) {
const cap_5 = G__4;
args.push("--cap-add", cap_5)
}
return null;

};
var dockerHardeningArgs = function (opts) {
const args_1 = ["run", "--rm"];
if (squint_core.truth_(opts.interactive)) {
args_1.push("-i")};
args_1.push("--init", "--name", opts.containerName, "--network", opts.network, "--memory", opts.memory, "--cpus", opts.cpus, "--pids-limit", opts.pidsLimit, "--security-opt", "no-new-privileges:true", "--user", opts.user);
if (squint_core.truth_(non_empty_QMARK_(opts.workdir))) {
args_1.push("--workdir", opts.workdir)};
append_cap_args_BANG_(args_1, opts);
if (squint_core.truth_(opts.readOnlyRoot)) {
args_1.push("--read-only", "--tmpfs", "/tmp:rw,exec,size=256m")};
return args_1;

};
var must = function (result, fallback_msg) {
const err_1 = result.error;
const msg_2 = ((squint_core.truth_(err_1)) ? (err_1.message) : (null));
assert_BANG_(result.ok, ((!(msg_2 == null)) ? (msg_2) : (((squint_core.truth_(fallback_msg)) ? (fallback_msg) : ("env error")))));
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
assert_BANG_(env.listFiles, "the environment cannot list files");
const ex_1 = ((squint_core.truth_(exclude)) ? (exclude) : (["node_modules"]));
const listing_2 = must((await env.listFiles(root, ({"exclude": ex_1}), context)), "listFiles failed");
return listing_2.entries.filter((function (entry) {
return ("file" === entry.kind);

})).map((function (entry) {
return entry.path;

}));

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
var build_literal_matcher = function (pattern, ignore_case_QMARK_) {
if (squint_core.truth_(ignore_case_QMARK_)) {
const needle_1 = pattern.toLowerCase();
return function (line) {
return line.toLowerCase().includes(needle_1);

};
} else {
return function (line) {
return line.includes(pattern);

}};

};
var build_regex_matcher = function (pattern, ignore_case_QMARK_) {
const regex_1 = (new RegExp(pattern, ((squint_core.truth_(ignore_case_QMARK_)) ? ("i") : (""))));
return function (line) {
return regex_1.test(line);

};

};
var build_line_matcher = function (params) {
const ignore_case_QMARK__1 = squint_core.boolean$(params.ignoreCase);
const pattern_2 = params.pattern;
if (squint_core.truth_(params.literal)) {
return build_literal_matcher(pattern_2, ignore_case_QMARK__1)} else {
return build_regex_matcher(pattern_2, ignore_case_QMARK__1)};

};
var emit_context_window_BANG_ = function (ctx, relative, lines, match_idx) {
const map___1_3 = ctx;
const map___1_4 = ((squint_core.truth_(squint_core.sequential_QMARK_(map___1_3))) ? (((squint_core.truth_(squint_core.vector_QMARK_(map___1_3))) ? (map___1_3) : (squint_core.seq_to_map_for_destructuring(map___1_3)))) : (map___1_3));
const ctx_lines_5 = squint_core.get(map___1_4, "ctx-lines");
const out_6 = squint_core.get(map___1_4, "out");
const state_7 = squint_core.get(map___1_4, "state");
const n_8 = lines.length;
const start_idx_9 = Math.max(0, (match_idx - ctx_lines_5));
const end_idx_10 = Math.min((n_8 - 1), (match_idx + ctx_lines_5));
let j_11 = start_idx_9;
while(true){
if ((j_11 <= end_idx_10)) {
const raw_line_12 = (() => {
const or_13_14 = lines[j_11];
if (squint_core.truth_(or_13_14)) {
return or_13_14} else {
return ""};

})().replace(cr_re, "");
const tr_15 = truncateLine(raw_line_12);
const sep_16 = ((squint_core._EQ_(j_11, match_idx)) ? (":") : ("-"));
if (squint_core.truth_(tr_15.wasTruncated)) {
(state_7["lines-truncated"] = true)};
out_6.push(`${relative??''}${sep_16??''}${(j_11 + 1)}${sep_16??''}${" "}${tr_15.text??''}`);
let G__17 = (j_11 + 1);
j_11 = G__17;
continue;
};
;break;
}
;

};
var check_aborted_BANG_ = function (context) {
const sig_1 = ((squint_core.truth_(context)) ? (context.abortSignal) : (null));
return assert_BANG_(squint_core.not(((squint_core.truth_(sig_1)) ? (sig_1.aborted) : (sig_1))), "Operation aborted");

};
var record_line_match_BANG_ = function (ctx, relative, lines, i) {
const map___1_3 = ctx;
const map___1_4 = ((squint_core.truth_(squint_core.sequential_QMARK_(map___1_3))) ? (((squint_core.truth_(squint_core.vector_QMARK_(map___1_3))) ? (map___1_3) : (squint_core.seq_to_map_for_destructuring(map___1_3)))) : (map___1_3));
const limit_5 = squint_core.get(map___1_4, "limit");
const state_6 = squint_core.get(map___1_4, "state");
const next_matches_7 = (state_6.matches + 1);
(state_6["matches"] = next_matches_7);
emit_context_window_BANG_(ctx, relative, lines, i);
if ((next_matches_7 >= limit_5)) {
return (state_6["limit-reached"] = true);
};

};
var scan_file_lines_BANG_ = function (ctx, relative, content) {
const map___1_3 = ctx;
const map___1_4 = ((squint_core.truth_(squint_core.sequential_QMARK_(map___1_3))) ? (((squint_core.truth_(squint_core.vector_QMARK_(map___1_3))) ? (map___1_3) : (squint_core.seq_to_map_for_destructuring(map___1_3)))) : (map___1_3));
const context_5 = squint_core.get(map___1_4, "context");
const matches_line_QMARK__6 = squint_core.get(map___1_4, "matches-line?");
const limit_7 = squint_core.get(map___1_4, "limit");
const state_8 = squint_core.get(map___1_4, "state");
const lines_9 = content.replace(crlf_re, "\n").replace(cr_re, "\n").split("\n");
const n_10 = lines_9.length;
let i_11 = 0;
while(true){
if ((((i_11 < n_10)) && ((state_8.matches < limit_7)))) {
check_aborted_BANG_(context_5);
if (squint_core.truth_(matches_line_QMARK__6((() => {
const or_12_13 = lines_9[i_11];
if (squint_core.truth_(or_12_13)) {
return or_12_13} else {
return ""};

})()))) {
record_line_match_BANG_(ctx, relative, lines_9, i_11)};
let G__14 = (i_11 + 1);
i_11 = G__14;
continue;
};
;break;
}
;

};
var file_matches_glob_QMARK_ = function (glob_pat, relative) {
if (squint_core.not(non_empty_QMARK_(glob_pat))) {
return true} else {
return matchesToolGlob(relative, glob_pat)};

};
var format_grep_response = function (out, state, limit) {
if ((state.matches === 0)) {
return ({"content": [({"type": "text", "text": "No matches found"})], "details": null})} else {
const truncation_1 = truncateHead(out.join("\n"), ({"maxLines": Number.MAX_SAFE_INTEGER}));
const details_2 = ({});
const notices_3 = [];
if (squint_core.truth_(state.limit_reached)) {
(details_2["matchLimitReached"] = limit);
notices_3.push(`${limit??''}${" matches limit reached"}`)};
if (squint_core.truth_(state.lines_truncated)) {
(details_2["linesTruncated"] = true);
notices_3.push("long lines truncated")};
if (squint_core.truth_(truncation_1.truncated)) {
(details_2["truncation"] = truncation_1);
notices_3.push(`${formatSize(DEFAULT_MAX_BYTES)??''}${" limit reached"}`)};
const body_4 = (((notices_3.length > 0)) ? (`${truncation_1.content??''}${"\n\n["}${notices_3.join(". ")??''}${"]"}`) : (truncation_1.content));
return ({"content": [({"type": "text", "text": body_4})], "details": (((Object.keys(details_2).length > 0)) ? (details_2) : (null))});
};

};
var resolve_grep_target = async function (env, root, context, exclude) {
const info_1 = must((await env.fileInfo(root, context)), "fileInfo failed");
if (("directory" === info_1.kind)) {
return ({"files": (await listRemoteFiles(env, root, context, ((squint_core.truth_(exclude)) ? (exclude) : (["node_modules"])))), "base": root})} else {
return ({"files": [path.posix.basename(root)], "base": path.posix.dirname(root)})};

};
var grep_files_BANG_ = async function (p__1) {
const map___1_3 = p__1;
const map___1_4 = ((squint_core.truth_(squint_core.sequential_QMARK_(map___1_3))) ? (((squint_core.truth_(squint_core.vector_QMARK_(map___1_3))) ? (map___1_3) : (squint_core.seq_to_map_for_destructuring(map___1_3)))) : (map___1_3));
const env_5 = squint_core.get(map___1_4, "env");
const base_6 = squint_core.get(map___1_4, "base");
const files_7 = squint_core.get(map___1_4, "files");
const glob_pat_8 = squint_core.get(map___1_4, "glob-pat");
const scan_ctx_9 = squint_core.get(map___1_4, "scan-ctx");
const map___10_12 = scan_ctx_9;
const map___10_13 = ((squint_core.truth_(squint_core.sequential_QMARK_(map___10_12))) ? (((squint_core.truth_(squint_core.vector_QMARK_(map___10_12))) ? (map___10_12) : (squint_core.seq_to_map_for_destructuring(map___10_12)))) : (map___10_12));
const context_14 = squint_core.get(map___10_13, "context");
const limit_15 = squint_core.get(map___10_13, "limit");
const state_16 = squint_core.get(map___10_13, "state");
for (let G__17 of squint_core.iterable(files_7)) {
const relative_18 = G__17;
if (squint_core.truth_((((state_16.matches < limit_15)) && (file_matches_glob_QMARK_(glob_pat_8, relative_18))))) {
const text_19 = (await env_5.readTextFile(path.posix.join(base_6, relative_18), context_14));
if (squint_core.truth_(text_19.ok)) {
scan_file_lines_BANG_(scan_ctx_9, relative_18, text_19.value)}}
}
return null;

};
var executeRemoteGrep = /* @__PURE__ */ (() => {
const impl7_1 = (async function (env, root, params, p__8) {
const vec___2_5 = p__8;
const context_6 = squint_core.nth(vec___2_5, 0, null);
const exclude_7 = squint_core.nth(vec___2_5, 1, null);
const map___8_10 = (await resolve_grep_target(env, root, context_6, exclude_7));
const map___8_11 = ((squint_core.truth_(squint_core.sequential_QMARK_(map___8_10))) ? (((squint_core.truth_(squint_core.vector_QMARK_(map___8_10))) ? (map___8_10) : (squint_core.seq_to_map_for_destructuring(map___8_10)))) : (map___8_10));
const files_12 = squint_core.get(map___8_11, "files");
const base_13 = squint_core.get(map___8_11, "base");
const ctx_lines_14 = ((((await (async () => {
const or_15_16 = params.context;
if (squint_core.truth_(or_15_16)) {
return or_15_16} else {
return 0};

})()) > 0)) ? (params.context) : (0));
const limit_17 = Math.max(1, ((!(params.limit == null)) ? (params.limit) : (100)));
const out_18 = [];
const state_19 = ({"matches": 0, "limit-reached": false, "lines-truncated": false});
const scan_ctx_20 = ({"context": context_6, "matches-line?": build_line_matcher(params), "ctx-lines": ctx_lines_14, "limit": limit_17, "out": out_18, "state": state_19});
(await grep_files_BANG_(({"env": env, "base": base_13, "files": files_12, "glob-pat": params.glob, "scan-ctx": scan_ctx_20})));
return format_grep_response(out_18, state_19, limit_17);

});
const f2 = (function (arg3, arg4, arg5, ...rest6) {
const self__23132__auto___21 = this;
return impl7_1.call(self__23132__auto___21, arg3, arg4, arg5, (((rest6.length === 0)) ? (null) : (rest6)));

});
(f2["squint$lang$variadic"] = impl7_1);
return f2;

})();

export { readManifestOciImage, createRemoteLsOps, resolveGuestUser, executeRemoteGrep, safeContainerTag, parseMemoryBytes, listRemoteFiles, must, createRemoteFindOps, dockerHardeningArgs, matchesToolGlob, isRootUser, inspectGuestManifest, parseDockerResources, parseDockerCapAdd }
