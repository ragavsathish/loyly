import * as squint_core from 'squint-cljs/core.js';
import { isRootUser, parseDockerResources, parseMemoryBytes, readManifestOciImage, resolveGuestUser, safeContainerTag } from './docker-common.mjs';
import Docker from 'dockerode';
import { createHash, randomBytes, randomUUID } from 'node:crypto';
import { existsSync, mkdirSync, readdirSync, readFileSync, writeFileSync } from 'node:fs';
import { join, resolve } from 'node:path';
import { PassThrough } from 'node:stream';
import { parseArgs } from 'node:util';
var PANEL_VM_RUN = "loyly.panel-vm-run.v1";
var docker = (new Docker());
var active_containers = (new Set());
var trimmed = function (v) {
if (squint_core.string_QMARK_(v)) {
return v.trim()} else {
return ""};

};
var non_empty_QMARK_ = function (v) {
return (trimmed(v).length > 0);

};
var file_sha = function (file_path) {
return createHash("sha256").update(readFileSync(file_path)).digest("hex");

};
var resolve_docker_image = async function (image_dir) {
const manifest_path_1 = join(image_dir, "manifest.json");
if (squint_core.truth_(existsSync(manifest_path_1))) {
} else {
throw (new Error(`${"panel image manifest missing: "}${manifest_path_1??''}`))};
const env_2 = process.env;
const image_digest_3 = `${"sha256:"}${file_sha(manifest_path_1)??''}`;
const p_img_4 = trimmed(env_2.LOYLY_PANEL_DOCKER_IMAGE);
const d_img_5 = trimmed(env_2.LOYLY_DOCKER_IMAGE);
const m_img_6 = trimmed(readManifestOciImage(image_dir));
const docker_image_7 = (((p_img_4.length > 0)) ? (p_img_4) : ((((d_img_5.length > 0)) ? (d_img_5) : ((((m_img_6.length > 0)) ? (m_img_6) : ("node:22-alpine"))))));
try{
(await docker.getImage(docker_image_7).inspect())}
catch(error_8){
throw (new Error(`${"panel Docker image not available locally ("}${docker_image_7??''}${"): "}${((squint_core.truth_((await (async () => {
const c__23639__auto___9 = Error;
const x__23640__auto___10 = error_8;
const ret__23641__auto___11 = (x__23640__auto___10 instanceof c__23639__auto___9);
return ret__23641__auto___11;

})()))) ? (error_8.message) : (`${error_8??''}`))??''}`))}
;
return ({"imageDigest": image_digest_3, "dockerImage": docker_image_7});

};
var cleanup_containers_BANG_ = async function () {
const tasks_1 = [];
for (let G__2 of squint_core.iterable(active_containers)) {
const c_3 = G__2;
active_containers.delete(c_3);
tasks_1.push(c_3.remove(({"force": true})).catch((function () {
return null;

})))
};
return (await Promise.allSettled(tasks_1));

};
for (let G__1 of squint_core.iterable([["SIGTERM", 143], ["SIGINT", 130]])) {
let vec___21 = G__1;
let sig2 = squint_core.nth(vec___21, 0, null);
let code3 = squint_core.nth(vec___21, 1, null);
process.once(sig2, (function () {
return cleanup_containers_BANG_().finally((function () {
return process.exit(code3);

}));

}))
};
var result_file_re = (new RegExp("^[0-9a-f-]{36}-result\\.json$", "i"));
var cljs_ext_re = /\.cljs$/;
var slash_re = (new RegExp("/", "g"));
var underscore_re = (new RegExp("_", "g"));
var run_worker = async function (opts) {
const worker_1 = opts.worker;
const bundle_2 = opts.bundle;
const here_3 = opts.here;
const docker_image_4 = opts.dockerImage;
const image_digest_5 = opts.imageDigest;
const candidate_6 = opts.candidate;
const out_7 = opts.out;
const candidate_sha_8 = opts.candidateSha256;
const resources_9 = opts.resources;
const dir_10 = join(out_7, worker_1.id);
mkdirSync(dir_10, ({"recursive": true}));
const cfg_11 = ({"candidate_sha256": candidate_sha_8, "source_files_sha256": candidate_sha_8, "item": worker_1.item, "feature": worker_1.feature, "tool": worker_1.tool, "technique": worker_1.technique});
if (squint_core.truth_(worker_1.probe)) {
(cfg_11["probe"] = worker_1.probe)};
writeFileSync(join(dir_10, "config.json"), JSON.stringify(cfg_11));
const container_name_12 = `loyly-panel-${safeContainerTag(worker_1.id, 24, "worker")??''}-${randomBytes(4).toString("hex")??''}`;
const guest_user_13 = resolveGuestUser(null);
const loyly_clj_dir_14 = resolve(here_3, "..", "loyly-clj");
const script_15 = worker_1.script;
const builtin_cljs_QMARK__16 = ((squint_core.not(bundle_2.sha256)) && (script_15.endsWith(".cljs")));
const cljs_module_17 = ((squint_core.truth_(builtin_cljs_QMARK__16)) ? (`${"loyly."}${script_15.replace(cljs_ext_re, "").replace(slash_re, ".").replace(underscore_re, "-")??''}`) : (null));
const worker_cmd_18 = ((squint_core.truth_(cljs_module_17)) ? (["node", "/loyly-clj/node_modules/nbb/cli.js", "-cp", "/loyly-clj/src", "-m", cljs_module_17]) : (["node", `${"/worker/"}${script_15??''}`]));
const script_host_path_19 = ((squint_core.truth_(builtin_cljs_QMARK__16)) ? (join(loyly_clj_dir_14, "src", "loyly", script_15)) : (join(bundle_2.root, script_15)));
const support_host_path_20 = join(loyly_clj_dir_14, "src", "loyly", "panel", "candidate.cljs");
const node_path_21 = ((squint_core.truth_(bundle_2.sha256)) ? ("/worker/node_modules:/harness/node_modules:/loyly-clj/node_modules") : ("/worker/node_modules:/loyly-clj/node_modules"));
const host_cfg_22 = ({"Init": true, "NetworkMode": "none", "Memory": parseMemoryBytes(resources_9.memory), "NanoCpus": Math.round((Number(resources_9.cpus) * 1000000000)), "PidsLimit": Number(resources_9.pidsLimit), "SecurityOpt": ["no-new-privileges:true"], "CapDrop": ["ALL"], "Binds": [`${candidate_6??''}${":/candidate:ro"}`, `${here_3??''}${":/harness:ro"}`, `${loyly_clj_dir_14??''}${":/loyly-clj:ro"}`, `${bundle_2.root??''}${":/worker:ro"}`, `${dir_10??''}${":/out:rw"}`]});
if (squint_core.truth_(isRootUser(guest_user_13))) {
(host_cfg_22["CapAdd"] = ["DAC_OVERRIDE", "FOWNER", "CHOWN"])};
const container_23 = (await docker.createContainer(({"Env": [`${"NODE_PATH="}${node_path_21??''}`, "HOME=/tmp"], "Image": docker_image_4, "name": container_name_12, "WorkingDir": "/worker", "HostConfig": host_cfg_22, "AttachStderr": true, "AttachStdout": true, "User": guest_user_13, "Cmd": worker_cmd_18})));
const started_24 = Date.now();
const stdout_chunks_25 = [];
const stderr_chunks_26 = [];
const state_27 = ({"timed-out": false, "exit-code": 1});
active_containers.add(container_23);
try{
const stream_28 = (await container_23.attach(({"stream": true, "stdout": true, "stderr": true})));
const out_pass_29 = (new PassThrough());
const err_pass_30 = (new PassThrough());
out_pass_29.on("data", (function (chunk) {
return stdout_chunks_25.push(chunk);

}));
err_pass_30.on("data", (function (chunk) {
return stderr_chunks_26.push(chunk);

}));
docker.modem.demuxStream(stream_28, out_pass_29, err_pass_30);
(await container_23.start());
const timer_31 = setTimeout((function () {
(state_27["timed-out"] = true);
return container_23.kill().catch((function () {
return null;

}));

}), resources_9.timeoutMs);
try{
const waited_32 = (await container_23.wait());
(state_27["exit-code"] = ((!(waited_32.StatusCode == null)) ? (waited_32.StatusCode) : (1)))}
finally{
clearTimeout(timer_31)}
}
finally{
active_containers.delete(container_23);
(await container_23.remove(({"force": true})).catch((function () {
return null;

})))}
;
const stopped_33 = Date.now();
const out_buf_34 = Buffer.concat(stdout_chunks_25);
const err_buf_35 = Buffer.concat(stderr_chunks_26);
const exit_code_36 = state_27.exit_code;
writeFileSync(join(dir_10, "vm-stdout.log"), out_buf_34);
writeFileSync(join(dir_10, "vm-stderr.log"), err_buf_35);
if (squint_core.truth_(state_27.timed_out)) {
throw (new Error(`${worker_1.id??''}${": Docker panel container timed out after "}${resources_9.timeoutMs??''}ms`))};
const result_files_37 = readdirSync(dir_10).filter((function (nm) {
return result_file_re.test(nm);

}));
if ((1 === result_files_37.length)) {
} else {
throw (new Error(`${worker_1.id??''}${": Docker container exited "}${exit_code_36??''}${" without one Allure result: "}${err_buf_35.toString()??''}`))};
const result_file_38 = result_files_37[0];
const result_39 = JSON.parse(readFileSync(join(dir_10, result_file_38), "utf8"));
const cljc_validator_40 = join(loyly_clj_dir_14, "src", "loyly", "runtime_profile_evidence.cljc");
const validator_path_41 = ((squint_core.truth_(existsSync(cljc_validator_40))) ? (cljc_validator_40) : (join(here_3, "runtime-profile-evidence.mjs")));
const package_lock_42 = join(here_3, "package-lock.json");
const receipt_name_43 = `${randomUUID()??''}${"-attachment.receipt.json"}`;
const runtime_worker_QMARK__44 = (((script_15 === "panel/runtime.cljs")) || ((script_15 === "panel-runtime.mjs")));
const receipt_45 = ({"started": started_24, "schema": "loyly.panel-vm-execution.v1", "image_manifest_sha256": image_digest_5.slice(7), "isolation": "docker-container", "mounts": ({"candidate": "read-only", "worker": "read-only", "output": "read-write"}), "vm_exit_code": exit_code_36, "imageDigest": image_digest_5, "oci_image": docker_image_4, "command": worker_cmd_18, "stopped": stopped_33, "worker_support_sha256": file_sha(support_host_path_20), "network": "none", "worker_script_sha256": file_sha(script_host_path_19), "candidate_sha256": candidate_sha_8, "worker": worker_1.id});
if (squint_core.truth_(bundle_2.sha256)) {
(receipt_45["worker_bundle_sha256"] = bundle_2.sha256)};
if (squint_core.truth_(existsSync(package_lock_42))) {
(receipt_45["package_lock_sha256"] = file_sha(package_lock_42))};
const otel_path_46 = join(here_3, "panel-otel-instrumentation.mjs");
if (squint_core.truth_(((("telemetry" === worker_1.id)) && (existsSync(otel_path_46))))) {
(receipt_45["instrumentation_sha256"] = file_sha(otel_path_46))};
if (((squint_core.not(bundle_2.sha256)) && (runtime_worker_QMARK__44))) {
(receipt_45["profile_validator_sha256"] = file_sha(validator_path_41));
(receipt_45["profile_otel_schema_sha256"] = file_sha(join(here_3, "panel-otel-metrics.schema.json")))};
writeFileSync(join(dir_10, receipt_name_43), `${JSON.stringify(receipt_45, null, 2)??''}${"\n"}`);
if (squint_core.truth_(result_39.attachments)) {
} else {
(result_39["attachments"] = [])};
result_39.attachments.push(({"name": "Docker container execution receipt", "source": receipt_name_43, "type": "application/json"}));
writeFileSync(join(dir_10, result_file_38), `${JSON.stringify(result_39, null, 2)??''}${"\n"}`);
const files_47 = [result_file_38];
const hashes_48 = ({});
for (let G__49 of squint_core.iterable(result_39.attachments)) {
const a_50 = G__49;
files_47.push(a_50.source)
};
for (let G__51 of squint_core.iterable(files_47)) {
const nm_52 = G__51;
(hashes_48[nm_52] = file_sha(join(dir_10, nm_52)))
};
return ({"started": started_24, "execution_receipt_sha256": hashes_48[receipt_name_43], "item": `${"@item-"}${worker_1.item??''}`, "tool": worker_1.tool, "start": result_39.start, "image_digest": image_digest_5, "stopped": stopped_33, "stop": result_39.stop, "status": result_39.status, "result": result_file_38, "id": worker_1.id, "files": hashes_48});

};
var pos_int_re = /^[1-9]\d*$/;
var main = async function () {
const parsed_1 = parseArgs(({"args": process.argv.slice(2), "options": ({"plan-json": ({"type": "string"})}), "strict": true}));
const plan_json_path_2 = parsed_1.values["plan-json"];
if (((squint_core.not(non_empty_QMARK_(plan_json_path_2))) || (squint_core.not(existsSync(plan_json_path_2))))) {
throw (new Error("usage: docker-panel-run.mjs --plan-json <resolved-plan.json>"))};
const plan_3 = JSON.parse(readFileSync(plan_json_path_2, "utf8"));
const original_4 = resolve(plan_3.original);
const image_5 = resolve(plan_3.image);
const out_6 = resolve(plan_3.out);
const here_7 = resolve(plan_3.pi_durable);
if (squint_core.truth_(existsSync(out_6))) {
throw (new Error(`${"panel VM output already exists: "}${out_6??''}`))};
const img_info_8 = (await resolve_docker_image(image_5));
const image_digest_9 = img_info_8.imageDigest;
const docker_image_10 = img_info_8.dockerImage;
const env_11 = process.env;
const t_in_12 = trimmed(env_11.LOYLY_PANEL_TIMEOUT_MS);
const timeout_raw_13 = (((t_in_12.length > 0)) ? (t_in_12) : ("180000"));
if (squint_core.truth_(pos_int_re.test(timeout_raw_13))) {
} else {
throw (new Error(`${"docker-panel: invalid timeout "}${timeout_raw_13??''}`))};
const base_res_14 = parseDockerResources(({"prefix": "docker-panel", "memory": ((!(env_11.LOYLY_PANEL_VM_MEMORY == null)) ? (env_11.LOYLY_PANEL_VM_MEMORY) : (env_11.LOYLY_VM_MEMORY)), "cpus": ((!(env_11.LOYLY_PANEL_VM_CPUS == null)) ? (env_11.LOYLY_PANEL_VM_CPUS) : (env_11.LOYLY_VM_CPUS)), "pidsLimit": env_11.LOYLY_DOCKER_PIDS_LIMIT, "defaultMemory": "2G", "defaultCpus": 2}));
const resources_15 = ({"memory": base_res_14.memory, "cpus": base_res_14.cpus, "pidsLimit": base_res_14.pidsLimit, "timeoutMs": Number(timeout_raw_13)});
const candidate_16 = join(original_4, "fenced-room", "impl");
mkdirSync(out_6, ({"recursive": true}));
const settled_17 = (await Promise.allSettled(plan_3.workers.map((function (worker) {
return run_worker(({"candidateSha256": plan_3.candidate_sha256, "candidate": candidate_16, "bundle": plan_3.bundle, "imageDigest": image_digest_9, "dockerImage": docker_image_10, "here": here_7, "out": out_6, "resources": resources_15, "worker": worker}));

}))));
const failures_18 = [];
const producers_19 = [];
for (let G__20 of squint_core.iterable(settled_17)) {
const row_21 = G__20;
if (("rejected" === row_21.status)) {
failures_18.push(`${row_21.reason??''}`)} else {
producers_19.push(row_21.value)}
};
if ((failures_18.length > 0)) {
throw (new Error(`${"Docker panel worker failed: "}${failures_18.join("; ")??''}`))};
const min_stopped_22 = squint_core.apply(Math.min, producers_19.map((function (r) {
return r.stopped;

})));
const max_started_23 = squint_core.apply(Math.max, producers_19.map((function (r) {
return r.started;

})));
const overlap_24 = (min_stopped_22 - max_started_23);
if ((overlap_24 <= 0)) {
throw (new Error(`${"panel Docker containers did not overlap (overlap="}${overlap_24}${"ms)"}`))};
const score_path_25 = plan_3.score_path;
const score_after_26 = ((squint_core.truth_((await (async () => {
const and_27_28 = non_empty_QMARK_(score_path_25);
if (squint_core.truth_(and_27_28)) {
return existsSync(score_path_25)} else {
return and_27_28};

})()))) ? (file_sha(score_path_25)) : (null));
if (squint_core._EQ_(score_after_26, plan_3.score_sha256)) {
} else {
throw (new Error("score changed during Docker panel grading"))};
const manifest_29 = ({"source_commit": plan_3.source_commit, "schema": PANEL_VM_RUN, "score_state": ((squint_core.truth_(plan_3.score_sha256)) ? ("filed") : ("pre-score")), "parallel_overlap_ms": overlap_24, "allure_schema_sha256": plan_3.allure_schema_sha256, "image_digest": image_digest_9, "plan_sha256": plan_3.plan_sha256, "worker_support_sha256": file_sha(join(resolve(here_7, "..", "loyly-clj"), "src", "loyly", "panel", "candidate.cljs")), "producers": producers_19, "original_score_unchanged": true, "original_score_sha256": plan_3.score_sha256, "candidate_sha256": plan_3.candidate_sha256});
if (squint_core.truth_(plan_3.bundle.sha256)) {
(manifest_29["worker_bundle_sha256"] = plan_3.bundle.sha256)};
writeFileSync(join(out_6, "manifest.json"), `${JSON.stringify(manifest_29, null, 2)??''}${"\n"}`);
return process.stdout.write(`${JSON.stringify(({"out": out_6, "image_digest": image_digest_9, "oci_image": docker_image_10, "parallel_overlap_ms": overlap_24, "workers": producers_19.map((function (p) {
return ({"id": p.id, "status": p.status});

}))}))??''}${"\n"}`);

};
main().catch((function (error) {
return cleanup_containers_BANG_().finally((function () {
process.stderr.write(`${"docker-panel-run: "}${((squint_core.truth_((() => {
const c__23639__auto___1 = Error;
const x__23640__auto___2 = error;
const ret__23641__auto___3 = (x__23640__auto___2 instanceof c__23639__auto___1);
return ret__23641__auto___3;

})())) ? (error.message) : (`${error??''}`))??''}${"\n"}`);
return process.exit(1);

}));

}));
