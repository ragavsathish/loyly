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
var assert_BANG_ = function (ok_QMARK_, msg) {
if (squint_core.truth_(ok_QMARK_)) {
return null} else {
throw (new Error(msg));
};

};
var resolve_docker_image = async function (image_dir) {
const manifest_path_1 = join(image_dir, "manifest.json");
assert_BANG_(existsSync(manifest_path_1), `${"panel image manifest missing: "}${manifest_path_1??''}`);
const env_2 = process.env;
const image_digest_3 = `${"sha256:"}${file_sha(manifest_path_1)??''}`;
const candidates_4 = [trimmed(env_2.LOYLY_PANEL_DOCKER_IMAGE), trimmed(env_2.LOYLY_DOCKER_IMAGE), trimmed(readManifestOciImage(image_dir)), "node:22-alpine"];
const docker_image_5 = squint_core.some((function (_PERCENT_1) {
if ((_PERCENT_1.length > 0)) {
return _PERCENT_1;
};

}), candidates_4);
try{
(await docker.getImage(docker_image_5).inspect())}
catch(error_6){
throw (new Error(`${"panel Docker image not available locally ("}${docker_image_5??''}${"): "}${((squint_core.truth_((await (async () => {
const c__23639__auto___7 = Error;
const x__23640__auto___8 = error_6;
const ret__23641__auto___9 = (x__23640__auto___8 instanceof c__23639__auto___7);
return ret__23641__auto___9;

})()))) ? (error_6.message) : (`${error_6??''}`))??''}`))}
;
return ({"imageDigest": image_digest_3, "dockerImage": docker_image_5});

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
let vec___29 = G__1;
let sig10 = squint_core.nth(vec___29, 0, null);
let code11 = squint_core.nth(vec___29, 1, null);
process.once(sig10, (function () {
return cleanup_containers_BANG_().finally((function () {
return process.exit(code11);

}));

}))
};
var result_file_re = (new RegExp("^[0-9a-f-]{36}-result\\.json$", "i"));
var cljs_ext_re = /\.cljs$/;
var slash_re = (new RegExp("/", "g"));
var underscore_re = (new RegExp("_", "g"));
var write_worker_config_BANG_ = function (dir, worker, candidate_sha) {
mkdirSync(dir, ({"recursive": true}));
const cfg_1 = ({"candidate_sha256": candidate_sha, "source_files_sha256": candidate_sha, "item": worker.item, "feature": worker.feature, "tool": worker.tool, "technique": worker.technique});
if (squint_core.truth_(worker.probe)) {
(cfg_1["probe"] = worker.probe)};
return writeFileSync(join(dir, "config.json"), JSON.stringify(cfg_1));

};
var resolve_worker_command = function (bundle, here, script) {
const loyly_clj_dir_1 = resolve(here, "..", "loyly-clj");
const builtin_cljs_QMARK__2 = ((squint_core.not(bundle.sha256)) && (script.endsWith(".cljs")));
const cljs_module_3 = ((squint_core.truth_(builtin_cljs_QMARK__2)) ? (`${"loyly."}${script.replace(cljs_ext_re, "").replace(slash_re, ".").replace(underscore_re, "-")??''}`) : (null));
return ({"loyly-clj-dir": loyly_clj_dir_1, "worker-cmd": ((squint_core.truth_(cljs_module_3)) ? (["node", "/loyly-clj/node_modules/nbb/cli.js", "-cp", "/loyly-clj/src", "-m", cljs_module_3]) : (["node", `${"/worker/"}${script??''}`])), "script-host-path": ((squint_core.truth_(builtin_cljs_QMARK__2)) ? (join(loyly_clj_dir_1, "src", "loyly", script)) : (join(bundle.root, script))), "support-host-path": join(loyly_clj_dir_1, "src", "loyly", "panel", "candidate.cljs"), "node-path": ((squint_core.truth_(bundle.sha256)) ? ("/worker/node_modules:/harness/node_modules:/loyly-clj/node_modules") : ("/worker/node_modules:/loyly-clj/node_modules"))});

};
var build_worker_container_spec = function (opts, dir, cmd_info) {
const map___1_3 = cmd_info;
const map___1_4 = ((squint_core.truth_(squint_core.sequential_QMARK_(map___1_3))) ? (((squint_core.truth_(squint_core.vector_QMARK_(map___1_3))) ? (map___1_3) : (squint_core.seq_to_map_for_destructuring(map___1_3)))) : (map___1_3));
const loyly_clj_dir_5 = squint_core.get(map___1_4, "loyly-clj-dir");
const worker_cmd_6 = squint_core.get(map___1_4, "worker-cmd");
const node_path_7 = squint_core.get(map___1_4, "node-path");
const worker_8 = opts.worker;
const bundle_9 = opts.bundle;
const resources_10 = opts.resources;
const guest_user_11 = resolveGuestUser(null);
const host_cfg_12 = ({"Init": true, "NetworkMode": "none", "Memory": parseMemoryBytes(resources_10.memory), "NanoCpus": Math.round((Number(resources_10.cpus) * 1000000000)), "PidsLimit": Number(resources_10.pidsLimit), "SecurityOpt": ["no-new-privileges:true"], "CapDrop": ["ALL"], "Binds": [`${opts.candidate??''}${":/candidate:ro"}`, `${opts.here??''}${":/harness:ro"}`, `${loyly_clj_dir_5??''}${":/loyly-clj:ro"}`, `${bundle_9.root??''}${":/worker:ro"}`, `${dir??''}${":/out:rw"}`]});
if (squint_core.truth_(isRootUser(guest_user_11))) {
(host_cfg_12["CapAdd"] = ["DAC_OVERRIDE", "FOWNER", "CHOWN"])};
return ({"Env": [`${"NODE_PATH="}${node_path_7??''}`, "HOME=/tmp"], "Image": opts.dockerImage, "name": `loyly-panel-${safeContainerTag(worker_8.id, 24, "worker")??''}-${randomBytes(4).toString("hex")??''}`, "WorkingDir": "/worker", "HostConfig": host_cfg_12, "AttachStderr": true, "AttachStdout": true, "User": guest_user_11, "Cmd": worker_cmd_6});

};
var run_worker_container = async function (container, timeout_ms) {
const started_1 = Date.now();
const stdout_chunks_2 = [];
const stderr_chunks_3 = [];
const state_4 = ({"timed_out": false, "exit_code": 1});
active_containers.add(container);
try{
const stream_5 = (await container.attach(({"stream": true, "stdout": true, "stderr": true})));
const out_pass_6 = (new PassThrough());
const err_pass_7 = (new PassThrough());
out_pass_6.on("data", (function (chunk) {
return stdout_chunks_2.push(chunk);

}));
err_pass_7.on("data", (function (chunk) {
return stderr_chunks_3.push(chunk);

}));
docker.modem.demuxStream(stream_5, out_pass_6, err_pass_7);
(await container.start());
const timer_8 = setTimeout((function () {
(state_4["timed_out"] = true);
return container.kill().catch((function () {
return null;

}));

}), timeout_ms);
try{
const waited_9 = (await container.wait());
(state_4["exit_code"] = ((!(waited_9.StatusCode == null)) ? (waited_9.StatusCode) : (1)))}
finally{
clearTimeout(timer_8)}
}
finally{
active_containers.delete(container);
(await container.remove(({"force": true})).catch((function () {
return null;

})))}
;
return ({"started": started_1, "stopped": Date.now(), "out-buf": Buffer.concat(stdout_chunks_2), "err-buf": Buffer.concat(stderr_chunks_3), "exit-code": state_4.exit_code, "timed-out": state_4.timed_out});

};
var attach_runtime_profile_hashes_BANG_ = function (receipt, loyly_clj_dir, here) {
const cljc_validator_1 = join(loyly_clj_dir, "src", "loyly", "runtime_profile_evidence.cljc");
const validator_path_2 = ((squint_core.truth_(existsSync(cljc_validator_1))) ? (cljc_validator_1) : (join(here, "runtime-profile-evidence.mjs")));
(receipt["profile_validator_sha256"] = file_sha(validator_path_2));
return (receipt["profile_otel_schema_sha256"] = file_sha(join(here, "panel-otel-metrics.schema.json")));

};
var runtime_worker_QMARK_ = function (worker) {
const script_1 = worker.script;
if ((script_1 === "panel/runtime.cljs")) {
return true} else {
return (script_1 === "panel-runtime.mjs")};

};
var attach_optional_receipt_hashes_BANG_ = function (receipt, opts, loyly_clj_dir) {
const worker_1 = opts.worker;
const bundle_2 = opts.bundle;
const here_3 = opts.here;
const package_lock_4 = join(here_3, "package-lock.json");
const otel_path_5 = join(here_3, "panel-otel-instrumentation.mjs");
if (squint_core.truth_(bundle_2.sha256)) {
(receipt["worker_bundle_sha256"] = bundle_2.sha256)};
if (squint_core.truth_(existsSync(package_lock_4))) {
(receipt["package_lock_sha256"] = file_sha(package_lock_4))};
if (squint_core.truth_(((("telemetry" === worker_1.id)) && (existsSync(otel_path_5))))) {
(receipt["instrumentation_sha256"] = file_sha(otel_path_5))};
if (squint_core.truth_(((squint_core.not(bundle_2.sha256)) && (runtime_worker_QMARK_(worker_1))))) {
attach_runtime_profile_hashes_BANG_(receipt, loyly_clj_dir, here_3)};
return receipt;

};
var build_execution_receipt = function (opts, cmd_info, run_res) {
const map___1_3 = cmd_info;
const map___1_4 = ((squint_core.truth_(squint_core.sequential_QMARK_(map___1_3))) ? (((squint_core.truth_(squint_core.vector_QMARK_(map___1_3))) ? (map___1_3) : (squint_core.seq_to_map_for_destructuring(map___1_3)))) : (map___1_3));
const loyly_clj_dir_5 = squint_core.get(map___1_4, "loyly-clj-dir");
const worker_cmd_6 = squint_core.get(map___1_4, "worker-cmd");
const script_host_path_7 = squint_core.get(map___1_4, "script-host-path");
const support_host_path_8 = squint_core.get(map___1_4, "support-host-path");
const worker_9 = opts.worker;
const receipt_10 = ({"started": squint_core.get(run_res, "started"), "schema": "loyly.panel-vm-execution.v1", "image_manifest_sha256": opts.imageDigest.slice(7), "isolation": "docker-container", "mounts": ({"candidate": "read-only", "worker": "read-only", "output": "read-write"}), "vm_exit_code": squint_core.get(run_res, "exit-code"), "imageDigest": opts.imageDigest, "oci_image": opts.dockerImage, "command": worker_cmd_6, "stopped": squint_core.get(run_res, "stopped"), "worker_support_sha256": file_sha(support_host_path_8), "network": "none", "worker_script_sha256": file_sha(script_host_path_7), "candidate_sha256": opts.candidateSha256, "worker": worker_9.id});
return attach_optional_receipt_hashes_BANG_(receipt_10, opts, loyly_clj_dir_5);

};
var attach_receipt_and_hash_BANG_ = function (dir, opts, cmd_info, run_res) {
const worker_1 = opts.worker;
const result_files_2 = readdirSync(dir).filter((function (nm) {
return result_file_re.test(nm);

}));
assert_BANG_((1 === result_files_2.length), `${worker_1.id??''}${": Docker container exited "}${squint_core.get(run_res, "exit-code")??''}${" without one Allure result: "}${squint_core.get(run_res, "err-buf").toString()??''}`);
const result_file_3 = result_files_2[0];
const result_4 = JSON.parse(readFileSync(join(dir, result_file_3), "utf8"));
const receipt_name_5 = `${randomUUID()??''}${"-attachment.receipt.json"}`;
const receipt_6 = build_execution_receipt(opts, cmd_info, run_res);
writeFileSync(join(dir, receipt_name_5), `${JSON.stringify(receipt_6, null, 2)??''}${"\n"}`);
if (squint_core.truth_(result_4.attachments)) {
} else {
(result_4["attachments"] = [])};
result_4.attachments.push(({"name": "Docker container execution receipt", "source": receipt_name_5, "type": "application/json"}));
writeFileSync(join(dir, result_file_3), `${JSON.stringify(result_4, null, 2)??''}${"\n"}`);
const files_7 = [result_file_3].concat(result_4.attachments.map((function (a) {
return a.source;

})));
const hashes_8 = ({});
for (let G__9 of squint_core.iterable(files_7)) {
const nm_10 = G__9;
(hashes_8[nm_10] = file_sha(join(dir, nm_10)))
};
return ({"started": squint_core.get(run_res, "started"), "execution_receipt_sha256": hashes_8[receipt_name_5], "item": `${"@item-"}${worker_1.item??''}`, "tool": worker_1.tool, "start": result_4.start, "image_digest": opts.imageDigest, "stopped": squint_core.get(run_res, "stopped"), "stop": result_4.stop, "status": result_4.status, "result": result_file_3, "id": worker_1.id, "files": hashes_8});

};
var run_worker = async function (opts) {
const worker_1 = opts.worker;
const dir_2 = join(opts.out, worker_1.id);
const cmd_info_3 = resolve_worker_command(opts.bundle, opts.here, worker_1.script);
write_worker_config_BANG_(dir_2, worker_1, opts.candidateSha256);
const container_4 = (await docker.createContainer(build_worker_container_spec(opts, dir_2, cmd_info_3)));
const run_res_5 = (await run_worker_container(container_4, opts.resources.timeoutMs));
writeFileSync(join(dir_2, "vm-stdout.log"), squint_core.get(run_res_5, "out-buf"));
writeFileSync(join(dir_2, "vm-stderr.log"), squint_core.get(run_res_5, "err-buf"));
assert_BANG_(squint_core.not(squint_core.get(run_res_5, "timed-out")), `${worker_1.id??''}${": Docker panel container timed out after "}${opts.resources.timeoutMs??''}ms`);
return attach_receipt_and_hash_BANG_(dir_2, opts, cmd_info_3, run_res_5);

};
var pos_int_re = /^[1-9]\d*$/;
var resolve_panel_resources = function () {
const env_1 = process.env;
const t_in_2 = trimmed(env_1.LOYLY_PANEL_TIMEOUT_MS);
const timeout_raw_3 = (((t_in_2.length > 0)) ? (t_in_2) : ("180000"));
assert_BANG_(pos_int_re.test(timeout_raw_3), `${"docker-panel: invalid timeout "}${timeout_raw_3??''}`);
const base_res_4 = parseDockerResources(({"prefix": "docker-panel", "memory": ((!(env_1.LOYLY_PANEL_VM_MEMORY == null)) ? (env_1.LOYLY_PANEL_VM_MEMORY) : (env_1.LOYLY_VM_MEMORY)), "cpus": ((!(env_1.LOYLY_PANEL_VM_CPUS == null)) ? (env_1.LOYLY_PANEL_VM_CPUS) : (env_1.LOYLY_VM_CPUS)), "pidsLimit": env_1.LOYLY_DOCKER_PIDS_LIMIT, "defaultMemory": "2G", "defaultCpus": 2}));
return ({"memory": base_res_4.memory, "cpus": base_res_4.cpus, "pidsLimit": base_res_4.pidsLimit, "timeoutMs": Number(timeout_raw_3)});

};
var collect_settled_producers = function (settled) {
const failures_1 = [];
const producers_2 = [];
for (let G__3 of squint_core.iterable(settled)) {
const row_4 = G__3;
if (("rejected" === row_4.status)) {
failures_1.push(`${row_4.reason??''}`)} else {
producers_2.push(row_4.value)}
};
assert_BANG_((failures_1.length === 0), `${"Docker panel worker failed: "}${failures_1.join("; ")??''}`);
return producers_2;

};
var verify_overlap_and_score_BANG_ = function (plan, producers) {
const min_stopped_1 = squint_core.apply(Math.min, producers.map((function (r) {
return r.stopped;

})));
const max_started_2 = squint_core.apply(Math.max, producers.map((function (r) {
return r.started;

})));
const overlap_3 = (min_stopped_1 - max_started_2);
const score_path_4 = plan.score_path;
const score_after_5 = ((squint_core.truth_((() => {
const and_6_7 = non_empty_QMARK_(score_path_4);
if (squint_core.truth_(and_6_7)) {
return existsSync(score_path_4)} else {
return and_6_7};

})())) ? (file_sha(score_path_4)) : (null));
assert_BANG_((overlap_3 > 0), `${"panel Docker containers did not overlap (overlap="}${overlap_3}${"ms)"}`);
assert_BANG_(squint_core._EQ_(score_after_5, plan.score_sha256), "score changed during Docker panel grading");
return overlap_3;

};
var write_panel_manifest_BANG_ = function (p__12) {
const map___1_3 = p__12;
const map___1_4 = ((squint_core.truth_(squint_core.sequential_QMARK_(map___1_3))) ? (((squint_core.truth_(squint_core.vector_QMARK_(map___1_3))) ? (map___1_3) : (squint_core.seq_to_map_for_destructuring(map___1_3)))) : (map___1_3));
const out_5 = squint_core.get(map___1_4, "out");
const plan_6 = squint_core.get(map___1_4, "plan");
const here_7 = squint_core.get(map___1_4, "here");
const img_info_8 = squint_core.get(map___1_4, "img-info");
const overlap_9 = squint_core.get(map___1_4, "overlap");
const producers_10 = squint_core.get(map___1_4, "producers");
const manifest_11 = ({"source_commit": plan_6.source_commit, "schema": PANEL_VM_RUN, "score_state": ((squint_core.truth_(plan_6.score_sha256)) ? ("filed") : ("pre-score")), "parallel_overlap_ms": overlap_9, "allure_schema_sha256": plan_6.allure_schema_sha256, "image_digest": img_info_8.imageDigest, "plan_sha256": plan_6.plan_sha256, "worker_support_sha256": file_sha(join(resolve(here_7, "..", "loyly-clj"), "src", "loyly", "panel", "candidate.cljs")), "producers": producers_10, "original_score_unchanged": true, "original_score_sha256": plan_6.score_sha256, "candidate_sha256": plan_6.candidate_sha256});
if (squint_core.truth_(plan_6.bundle.sha256)) {
(manifest_11["worker_bundle_sha256"] = plan_6.bundle.sha256)};
return writeFileSync(join(out_5, "manifest.json"), `${JSON.stringify(manifest_11, null, 2)??''}${"\n"}`);

};
var main = async function () {
const parsed_1 = parseArgs(({"args": process.argv.slice(2), "options": ({"plan-json": ({"type": "string"})}), "strict": true}));
const plan_json_path_2 = parsed_1.values["plan-json"];
assert_BANG_((await (async () => {
const and_3_4 = non_empty_QMARK_(plan_json_path_2);
if (squint_core.truth_(and_3_4)) {
return existsSync(plan_json_path_2)} else {
return and_3_4};

})()), "usage: docker-panel-run.mjs --plan-json <resolved-plan.json>");
const plan_5 = JSON.parse(readFileSync(plan_json_path_2, "utf8"));
const out_6 = resolve(plan_5.out);
const here_7 = resolve(plan_5.pi_durable);
assert_BANG_(squint_core.not(existsSync(out_6)), `${"panel VM output already exists: "}${out_6??''}`);
const img_info_8 = (await resolve_docker_image(resolve(plan_5.image)));
const resources_9 = resolve_panel_resources();
const candidate_10 = join(resolve(plan_5.original), "fenced-room", "impl");
mkdirSync(out_6, ({"recursive": true}));
const settled_11 = (await Promise.allSettled(plan_5.workers.map((function (worker) {
return run_worker(({"candidateSha256": plan_5.candidate_sha256, "candidate": candidate_10, "bundle": plan_5.bundle, "imageDigest": img_info_8.imageDigest, "dockerImage": img_info_8.dockerImage, "here": here_7, "out": out_6, "resources": resources_9, "worker": worker}));

}))));
const producers_12 = collect_settled_producers(settled_11);
const overlap_13 = verify_overlap_and_score_BANG_(plan_5, producers_12);
write_panel_manifest_BANG_(({"out": out_6, "plan": plan_5, "here": here_7, "img-info": img_info_8, "overlap": overlap_13, "producers": producers_12}));
return process.stdout.write(`${JSON.stringify(({"out": out_6, "image_digest": img_info_8.imageDigest, "oci_image": img_info_8.dockerImage, "parallel_overlap_ms": overlap_13, "workers": producers_12.map((function (p) {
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
