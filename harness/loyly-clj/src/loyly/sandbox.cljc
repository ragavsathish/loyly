(ns loyly.sandbox
  "Unified room sandbox abstraction across wasm (Wasmtime WASIp3), docker, Gondolin vm, and host (.cljc).

   Provides one mount/env/network/resource contract for Löyly rooms:
     - wasm   : Wasmtime WASI capability sandbox (defaults to WASIp3:
                `-W component-model-async=y -S p3=y`, explicit `--dir host::guest`,
                explicit `--env`, zero ambient FS/env/network, optional `--fuel` & `serve`)
     - docker : isolated `docker run --rm --init` container with :ro/:rw mounts,
                --network=none by default, capability drop, PID/memory/CPU bounds
     - vm     : Gondolin QEMU VM daemon (harness/pi-durable/gondolin-vm.ts)
     - host   : fenced directory on host OS (no container/VM isolation)

   Pure validation + command construction work identically on Babashka and Node."
  (:require [clojure.string :as str]
            [loyly.builder-host :as bh]
            [loyly.hjson :as hjson]
            [loyly.platform :as plat]))

(def BACKENDS
  ["wasm" "docker" "vm" "host"])

(def WASI_VERSIONS
  #{"p3" "p2" "p1"})

(def ROLES
  ["builder" "grader" "blind" "panel"])

(def ^:private safe-env-key #"^[A-Za-z_][A-Za-z0-9_]*$")
(def ^:private addr-re #"^[0-9A-Za-z._-]+:[1-9]\d{0,4}$")

(defn- normalize-key [v]
  (cond
    (keyword? v) (name v)
    (string? v) (str/trim v)
    :else ""))

(defn- valid-guest-path? [p]
  (and (string? p)
       (str/starts-with? p "/")
       (not (some #{".."} (str/split p #"/")))))

(defn- normalize-mount [m]
  (let [host (or (:host m) (get m "host"))
        guest (or (:guest m) (get m "guest"))
        ro? (boolean (if (contains? m :readonly?)
                       (:readonly? m)
                       (get m "readonly")))]
    (when (or (not (string? host)) (str/blank? host))
      (throw (ex-info "sandbox mount requires a host path" {:mount m})))
    (when-not (valid-guest-path? guest)
      (throw (ex-info (str "sandbox guest mount must be an absolute path without '..': " guest)
                      {:mount m})))
    {:host (plat/absolutize host)
     :guest guest
     :readonly? ro?}))

(defn- normalize-env [env]
  (into {}
        (map (fn [[k v]]
               (let [ks (normalize-key k)]
                 (when-not (re-matches safe-env-key ks)
                   (throw (ex-info (str "invalid sandbox env key: " ks) {:key ks})))
                 [ks (str v)])))
        (or env {})))

(defn validate-spec
  "Validate and normalize a sandbox execution spec map (keyword or string keys)."
  [raw]
  (when-not (map? raw)
    (throw (ex-info "sandbox spec must be a map" {})))
  (let [backend (normalize-key (or (:backend raw) (get raw "backend") "docker"))
        _ (when-not (some #{backend} BACKENDS)
            (throw (ex-info (str "unknown sandbox backend: " backend " (expected wasm|docker|vm|host)")
                            {:backend backend})))
        network (normalize-key (or (:network raw) (get raw "network") "none"))
        _ (when-not (#{"none" "allow"} network)
            (throw (ex-info (str "invalid sandbox network mode: " network " (expected none|allow)")
                            {:network network})))
        mounts (mapv normalize-mount (or (:mounts raw) (get raw "mounts") []))
        guests (mapv :guest mounts)
        _ (when-not (= (count guests) (count (set guests)))
            (throw (ex-info "sandbox guest mount paths must be unique" {:guests guests})))
        workdir (or (:workdir raw) (get raw "workdir") bh/GUEST_WORKSPACE)
        _ (when-not (valid-guest-path? workdir)
            (throw (ex-info (str "invalid sandbox workdir: " workdir) {:workdir workdir})))
        cmd (vec (or (:cmd raw) (get raw "cmd") []))
        module (or (:module raw) (get raw "module"))
        wasi (normalize-key (or (:wasi raw) (get raw "wasi") "p3"))
        _ (when-not (contains? WASI_VERSIONS wasi)
            (throw (ex-info (str "invalid WASI version: " wasi " (expected p3|p2|p1)") {:wasi wasi})))
        serve? (boolean (if (contains? raw :serve?) (:serve? raw) (get raw "serve")))
        http? (boolean (if (contains? raw :http?) (:http? raw) (or (get raw "http") serve?)))
        addr (or (:addr raw) (get raw "addr"))
        _ (when (and (some? addr) (not (re-matches addr-re (str addr))))
            (throw (ex-info (str "invalid sandbox listen addr: " addr) {:addr addr})))
        _ (when (= backend "wasm")
            (let [target (or module (first cmd))]
              (when (or (not (string? target))
                        (not (re-matches #".*\.(?:wasm|cwasm)$" target)))
                (throw (ex-info "wasm sandbox requires a .wasm or .cwasm module path" {:module target})))))
        _ (when (and (not= backend "wasm")
                     (or (empty? cmd) (some #(not (string? %)) cmd)))
            (throw (ex-info "sandbox spec requires a non-empty command vector of strings" {})))
        _ (when (and (= backend "wasm") (some #(not (string? %)) cmd))
            (throw (ex-info "wasm sandbox command args must be strings" {})))
        fuel (or (:fuel raw) (get raw "fuel"))
        _ (when (and (some? fuel) (or (not (integer? fuel)) (<= fuel 0)))
            (throw (ex-info "wasm sandbox fuel must be a positive integer" {:fuel fuel})))
        image (or (:image raw) (get raw "image"))
        _ (when (and (= backend "docker") (or (not (string? image)) (str/blank? image)))
            (throw (ex-info "docker sandbox requires a pinned :image" {})))
        room (or (:room raw) (get raw "room") (some-> (first mounts) :host))
        _ (when (and (= backend "vm") (or (not (string? room)) (str/blank? room)))
            (throw (ex-info "vm sandbox requires a :room or primary mount" {})))
        memory (or (:memory raw) (get raw "memory"))
        cpus (or (:cpus raw) (get raw "cpus"))
        resources (bh/validate-vm-resources
                   (cond-> {}
                     (some? memory) (assoc "LOYLY_VM_MEMORY" (str memory))
                     (some? cpus) (assoc "LOYLY_VM_CPUS" (str cpus))))
        pids-limit (or (:pids-limit raw) (get raw "pids_limit") 256)
        _ (when (or (not (integer? pids-limit)) (< pids-limit 16))
            (throw (ex-info "sandbox pids_limit must be an integer >= 16" {:pids-limit pids-limit})))
        env (normalize-env (or (:env raw) (get raw "env")))
        allowed-hosts (vec (or (:allowed-hosts raw) (get raw "allowed_hosts")
                               (if (= network "allow") bh/ALLOWED_HOSTS [])))
        readonly-inputs? (boolean (if (contains? raw :readonly-inputs?)
                                    (:readonly-inputs? raw)
                                    (get raw "readonly_inputs")))]
    {:backend backend
     :wasi wasi
     :serve? serve?
     :http? http?
     :addr addr
     :network network
     :mounts mounts
     :workdir workdir
     :cmd cmd
     :module (when module (plat/absolutize module))
     :fuel fuel
     :image image
     :room (when room (plat/absolutize room))
     :memory (:memory resources)
     :cpus (:cpus resources)
     :pids-limit pids-limit
     :env env
     :allowed-hosts allowed-hosts
     :readonly-inputs? readonly-inputs?
     :repo (some-> (or (:repo raw) (get raw "repo")) plat/absolutize)}))

(defn room-spec
  "Build a canonical sandbox spec for a Löyly room role (:builder|:grader|:blind|:panel)."
  [role {:keys [backend wasi serve? http? addr room work packet candidate worker out
                image module fuel cmd memory cpus network]
         :or {backend "docker" wasi "p3"}}]
  (let [r (normalize-key role)
        common {:backend backend :wasi wasi :serve? serve? :http? http? :addr addr
                :image image :module module :fuel fuel :memory memory :cpus cpus :cmd cmd}]
    (when-not (some #{r} ROLES)
      (throw (ex-info (str "unknown sandbox room role: " r) {:role r})))
    (validate-spec
     (case r
       "builder"
       (assoc common
              :room room
              :mounts [{:host room :guest bh/GUEST_WORKSPACE :readonly? false}]
              :workdir bh/GUEST_WORKSPACE
              :network (or network "none"))

       "grader"
       (assoc common
              :room room
              :mounts (cond-> [{:host (plat/path room "plan")
                                :guest (str bh/GUEST_WORKSPACE "/plan")
                                :readonly? true}
                               {:host (plat/path room "impl")
                                :guest (str bh/GUEST_WORKSPACE "/impl")
                                :readonly? true}]
                        work (conj {:host work
                                    :guest (str bh/GUEST_WORKSPACE "/work")
                                    :readonly? false}))
              :workdir bh/GUEST_WORKSPACE
              :readonly-inputs? true
              :network "none")

       "blind"
       (assoc common
              :room packet
              :mounts [{:host packet :guest bh/GUEST_WORKSPACE :readonly? true}]
              :workdir bh/GUEST_WORKSPACE
              :readonly-inputs? true
              :network "none")

       "panel"
       (assoc common
              :room candidate
              :mounts [{:host candidate :guest "/candidate" :readonly? true}
                       {:host worker :guest "/worker" :readonly? true}
                       {:host out :guest "/out" :readonly? false}]
              :workdir "/out"
              :readonly-inputs? true
              :network "none")))))

(defn build-command
  "Translate a validated sandbox spec into {:backend :cmd :cwd :env} without side effects."
  [raw-spec]
  (let [spec (validate-spec raw-spec)
        {:keys [backend wasi serve? http? addr network mounts workdir cmd module fuel
                image room memory cpus pids-limit env allowed-hosts readonly-inputs? repo]} spec]
    (case backend
      "wasm"
      (let [wasm-bin (or module (plat/absolutize (first cmd)))
            guest-args (if module cmd (vec (rest cmd)))
            subcmd (if serve? "serve" "run")
            p3-args (when (= wasi "p3") ["-W" "component-model-async=y" "-S" "p3=y"])
            http-args (when (and http? (not serve?)) ["-S" "http=y"])
            addr-args (when (and serve? addr) ["--addr" addr])
            dir-args (mapcat (fn [{:keys [host guest]}]
                               ["--dir" (str host "::" guest)])
                             mounts)
            env-args (mapcat (fn [[k v]] ["--env" (str k "=" v)]) (sort-by key env))
            net-args (when (= network "allow") ["-S" "inherit-network=y"])
            fuel-args (when fuel ["--fuel" (str fuel)])
            wasm-cmd (vec (concat ["wasmtime" subcmd]
                                  p3-args
                                  http-args
                                  addr-args
                                  dir-args
                                  env-args
                                  net-args
                                  fuel-args
                                  [wasm-bin]
                                  (when-not serve? guest-args)))]
        {:backend "wasm"
         :wasi wasi
         :cmd wasm-cmd
         :cwd (or room (plat/cwd))
         :env {}})

      "docker"
      (let [net-flag (if (= network "none") "none" "bridge")
            mount-args (mapcat (fn [{:keys [host guest readonly?]}]
                                 ["-v" (str host ":" guest ":" (if readonly? "ro" "rw"))])
                               mounts)
            env-args (mapcat (fn [[k v]] ["-e" (str k "=" v)]) (sort-by key env))
            docker-cmd (vec (concat ["docker" "run" "--rm" "--init"
                                     "--network" net-flag
                                     "--cap-drop" "ALL"
                                     "--pids-limit" (str pids-limit)
                                     "--memory" memory
                                     "--cpus" (str cpus)
                                     "-w" workdir]
                                    mount-args
                                    env-args
                                    [image]
                                    cmd))]
        {:backend "docker"
         :cmd docker-cmd
         :cwd (or room (plat/cwd))
         :env {}})

      "vm"
      (let [pi-dir (if repo
                     (plat/path repo "harness" "pi-durable")
                     (plat/path "harness" "pi-durable"))
            shim (plat/path pi-dir "gondolin-vm.ts")
            vm-env (merge env
                          {"LOYLY_GUEST_WORKSPACE" workdir
                           "LOYLY_GUEST_USER" bh/GUEST_USER
                           "LOYLY_ALLOWED_HOSTS" (hjson/compact-json allowed-hosts)
                           "LOYLY_ROOM_READONLY_INPUTS" (if readonly-inputs? "1" "0")
                           "LOYLY_VM_MEMORY" memory
                           "LOYLY_VM_CPUS" (str cpus)})]
        {:backend "vm"
         :cmd (into ["node" shim room] cmd)
         :cwd pi-dir
         :env vm-env})

      "host"
      (let [cwd (or room (some-> (first mounts) :host) (plat/cwd))]
        {:backend "host"
         :cmd cmd
         :cwd cwd
         :env env}))))

(defn detect-backends
  "Probe which sandbox backends are available on the current host."
  ([] (detect-backends nil))
  ([{:keys [exec-fn exists-fn]}]
   (let [run (or exec-fn #(plat/exec-sync %))
         exists? (or exists-fn plat/exists?)
         wasm-res (try (run ["wasmtime" "--version"])
                       (catch #?(:clj Exception :cljs :default) _ {:exit 1}))
         wasm-ok? (zero? (:exit wasm-res))
         docker-res (try (run ["docker" "info" "--format" "{{.ServerVersion}}"])
                         (catch #?(:clj Exception :cljs :default) _ {:exit 1}))
         docker-ok? (zero? (:exit docker-res))
         qemu-x86? (try (zero? (:exit (run ["which" "qemu-system-x86_64"])))
                        (catch #?(:clj Exception :cljs :default) _ false))
         qemu-arm? (try (zero? (:exit (run ["which" "qemu-system-aarch64"])))
                        (catch #?(:clj Exception :cljs :default) _ false))
         kvm? (boolean (exists? "/dev/kvm"))
         vm-ok? (boolean (or qemu-x86? qemu-arm?))]
     (array-map
      "wasm" (cond-> (array-map "available" wasm-ok? "wasi" "p3" "isolation" "wasi-p3-capability-sandbox")
               wasm-ok? (assoc "version" (str/trim (str (:out wasm-res)))))
      "docker" (cond-> (array-map "available" docker-ok? "isolation" "container-namespaces")
                 docker-ok? (assoc "version" (str/trim (str (:out docker-res)))))
      "vm" (array-map "available" vm-ok? "kvm" kvm? "isolation" "qemu-guest-kernel")
      "host" (array-map "available" true "isolation" "directory-only")
      "recommended" (cond
                      wasm-ok? "wasm"
                      docker-ok? "docker"
                      (and vm-ok? kvm?) "vm"
                      :else "host")))))

(defn exec!
  "Validate mounts on disk and execute a sandbox spec via `exec-fn` or `plat/exec-sync`."
  ([raw-spec] (exec! raw-spec nil))
  ([raw-spec {:keys [exec-fn]}]
   (let [spec (validate-spec raw-spec)
         _ (doseq [{:keys [host]} (:mounts spec)]
             (when-not (plat/exists? host)
               (throw (ex-info (str "sandbox host mount path does not exist: " host) {:host host}))))
         plan (build-command spec)
         runner (or exec-fn
                    (fn [{:keys [cmd cwd env]}]
                      (plat/exec-sync cmd {:dir cwd
                                           :env (merge (plat/getenv) env)})))
         res (runner plan)]
     (assoc res
            :backend (:backend plan)
            :cmd (:cmd plan)))))
