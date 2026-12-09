import * as squint_core from 'squint-cljs/core.js';
import { packagedDaemon } from '@earendil-works/pi-env';
import { dockerHardeningArgs, parseDockerCapAdd, parseDockerResources, readManifestOciImage, resolveGuestUser, safeContainerTag } from './docker-common.mjs';
import { spawn, spawnSync } from 'node:child_process';
import { randomBytes } from 'node:crypto';
import { existsSync } from 'node:fs';
import { basename, join, resolve } from 'node:path';
var fail_BANG_ = /* @__PURE__ */ (() => {
let f13_1 = null;
const impl16_2 = (function (msg) {
return fail_BANG_(msg, 2);

});
const impl17_3 = (function (msg, code) {
process.stderr.write(`${msg??''}${"\n"}`);
return process.exit(code);

});
f13_1 = (function (...args14) {
const self18_4 = this;
const G__19_5 = args14.length;
switch (G__19_5) {case 1:
return impl16_2.call(self18_4, args14[0]);

break;
case 2:
return impl17_3.call(self18_4, args14[0], args14[1]);

break;
default:
throw (new Error(`${"Invalid arity: "}${args14.length??''}`))};

});
return f13_1;

})();
var trimmed = function (v) {
if (squint_core.string_QMARK_(v)) {
return v.trim()} else {
return ""};

};
var non_empty_QMARK_ = function (v) {
return (trimmed(v).length > 0);

};
var env = process.env;
var GUEST_DAEMON = "/opt/pi-env/pi-env";
var GUEST_WORKSPACE = ((squint_core.truth_(non_empty_QMARK_(env.LOYLY_GUEST_WORKSPACE))) ? (env.LOYLY_GUEST_WORKSPACE) : ("/workspace"));
var GUEST_USER = resolveGuestUser(env.LOYLY_GUEST_USER);
var DOCKER_IMAGE = (() => {
const explicit_1 = trimmed(env.LOYLY_DOCKER_IMAGE);
const manifest_dir_2 = ((squint_core.truth_(non_empty_QMARK_(env.LOYLY_DOCKER_MANIFEST_DIR))) ? (env.LOYLY_DOCKER_MANIFEST_DIR) : (env.GONDOLIN_GUEST_DIR));
const from_manifest_3 = readManifestOciImage(manifest_dir_2);
if ((explicit_1.length > 0)) {
return explicit_1} else {
if (squint_core.truth_(non_empty_QMARK_(from_manifest_3))) {
return from_manifest_3} else {
return "node:22-alpine"}};

})();
var argv = process.argv.slice(2);
var room_arg = argv[0];
var daemon_args = argv.slice(1);
if (((squint_core.not(non_empty_QMARK_(room_arg))) || (!("serve" === daemon_args[0])))) {
fail_BANG_("usage: docker-vm.mjs <room> serve --token <hex>")};
var room = resolve(room_arg);
if (squint_core.truth_(existsSync(room))) {
} else {
fail_BANG_(`${"docker-vm: room directory does not exist: "}${room??''}`)};
var readonly_inputs_QMARK_ = ("1" === env.LOYLY_ROOM_READONLY_INPUTS);
if (squint_core.truth_(readonly_inputs_QMARK_)) {
for (let G__1 of squint_core.iterable(["impl", "plan"])) {
let sub20 = G__1;
const sub_path_2 = join(room, sub20);
if (squint_core.truth_(existsSync(sub_path_2))) {
} else {
fail_BANG_(`${"docker-vm: missing readonly input directory: "}${sub_path_2??''}`)}
}};
var allowed_list = ((squint_core.truth_(non_empty_QMARK_(env.LOYLY_ALLOWED_HOSTS))) ? (JSON.parse(env.LOYLY_ALLOWED_HOSTS)) : ([]));
var docker_network = (() => {
const net_in_1 = trimmed(env.LOYLY_DOCKER_NETWORK);
if ((net_in_1.length > 0)) {
return net_in_1} else {
if ((allowed_list.length === 0)) {
return "none"} else {
return "bridge"}};

})();
var resources = (() => {
try{
return parseDockerResources(({"prefix": "docker-vm", "memory": env.LOYLY_VM_MEMORY, "cpus": env.LOYLY_VM_CPUS, "pidsLimit": env.LOYLY_DOCKER_PIDS_LIMIT, "defaultMemory": "4G", "defaultCpus": 4}));
}
catch(e_1){
return fail_BANG_(((squint_core.truth_((() => {
const c__23639__auto___2 = Error;
const x__23640__auto___3 = e_1;
const ret__23641__auto___4 = (x__23640__auto___3 instanceof c__23639__auto___2);
return ret__23641__auto___4;

})())) ? (e_1.message) : (`${e_1??''}`)));
}

})();
var cap_add = (() => {
try{
return parseDockerCapAdd(env.LOYLY_DOCKER_CAP_ADD);
}
catch(e_1){
return fail_BANG_(((squint_core.truth_((() => {
const c__23639__auto___2 = Error;
const x__23640__auto___3 = e_1;
const ret__23641__auto___4 = (x__23640__auto___3 instanceof c__23639__auto___2);
return ret__23641__auto___4;

})())) ? (e_1.message) : (`${e_1??''}`)));
}

})();
var daemon_path = packagedDaemon(({"platform": "linux", "arch": ((("arm64" === process.arch)) ? ("arm64") : ("x64"))}));
var container_name = `loyly-pienv-${safeContainerTag(basename(room), 28, "room")??''}-${randomBytes(4).toString("hex")??''}`;
var cap_drop = ((!(env.LOYLY_DOCKER_CAP_DROP == null)) ? (env.LOYLY_DOCKER_CAP_DROP.trim()) : ("ALL"));
var docker_args = (() => {
const base_1 = dockerHardeningArgs(({"pidsLimit": resources.pidsLimit, "readOnlyRoot": ("1" === env.LOYLY_DOCKER_READ_ONLY), "interactive": true, "memory": resources.memory, "capAdd": cap_add, "capDrop": cap_drop, "network": docker_network, "workdir": GUEST_WORKSPACE, "user": GUEST_USER, "containerName": container_name, "cpus": resources.cpus}));
base_1.push("-v", `${room??''}${":"}${GUEST_WORKSPACE??''}${":rw"}`);
if (squint_core.truth_(readonly_inputs_QMARK_)) {
base_1.push("-v", `${join(room, "impl")??''}${":"}${GUEST_WORKSPACE??''}${"/impl:ro"}`, "-v", `${join(room, "plan")??''}${":"}${GUEST_WORKSPACE??''}${"/plan:ro"}`)};
base_1.push("-v", `${daemon_path??''}${":"}${GUEST_DAEMON??''}${":ro"}`, DOCKER_IMAGE, GUEST_DAEMON);
for (let G__2 of squint_core.iterable(daemon_args)) {
const a_3 = G__2;
base_1.push(a_3)
};
return base_1;

})();
var child = spawn("docker", docker_args, ({"stdio": ["inherit", "inherit", "inherit"]}));
var cleaning = squint_core.atom(false);
var force_remove_container_BANG_ = function () {
if (squint_core.truth_(squint_core.deref(cleaning))) {
return null} else {
squint_core.reset_BANG_(cleaning, true);
return spawnSync("docker", ["rm", "-f", container_name], ({"stdio": "ignore"}));
};

};
var shutdown_BANG_ = function (code) {
child.kill("SIGTERM");
force_remove_container_BANG_();
return process.exit(code);

};
process.once("SIGTERM", (function () {
return shutdown_BANG_(143);

}));
process.once("SIGINT", (function () {
return shutdown_BANG_(130);

}));
child.on("error", (function (error) {
force_remove_container_BANG_();
return fail_BANG_(`${"docker-vm: "}${error.message??''}`, 1);

}));
child.on("exit", (function (code, signal) {
if (squint_core.truth_(signal)) {
force_remove_container_BANG_();
return process.exit(128);
} else {
return process.exit(((!(code == null)) ? (code) : (1)))};

}));
