(ns loyly.sandbox
  "Unified room sandbox abstraction across docker, Gondolin vm, and host (.cljc).

   Provides one mount/env/network/resource contract for Löyly rooms:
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
  ["docker" "vm" "host"])

(def ROLES
  ["builder" "grader" "blind" "panel"])

(def PHASE-ROLES
  {"prepare"      "builder"
   "build"        "builder"
   "gate"         "builder"
   "grade"        "grader"
   "blind-review" "blind"
   "panel"        "panel"})

(def COMPOSE-FILENAMES
  ["compose.yml" "compose.yaml" "docker-compose.yml" "docker-compose.yaml"])

(def ^:private safe-env-key #"^[A-Za-z_][A-Za-z0-9_]*$")
(def ^:private forbidden-ns-modes #{"host"})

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

(defn resolve-project-compose
  "Locate a project's Compose file under <repo>/harness/project/<project>/ if present."
  [repo project]
  (when (and (string? repo) (not (str/blank? repo))
             (string? project) (not (str/blank? project)))
    (let [dir (plat/path repo "harness" "project" project)]
      (first (filter plat/regular-file?
                     (map #(plat/path dir %) COMPOSE-FILENAMES))))))

(defn- host-bind-volume? [v]
  (cond
    (map? v)
    (let [t (normalize-key (or (:type v) (get v "type")))
          src (str (or (:source v) (get v "source") ""))]
      (or (= t "bind")
          (str/includes? src "docker.sock")
          (str/starts-with? src "/")
          (str/starts-with? src ".")
          (str/starts-with? src "~")))

    (string? v)
    (let [src (first (str/split v #":"))]
      (or (str/includes? v "docker.sock")
          (str/starts-with? src "/")
          (str/starts-with? src ".")
          (str/starts-with? src "~")))

    :else false))

(defn- forbidden-namespace-mode? [v]
  (let [s (normalize-key v)]
    (or (contains? forbidden-ns-modes s)
        (str/starts-with? s "container:")
        (str/starts-with? s "service:"))))

(defn- validate-compose-service! [svc-name svc]
  (when-not (map? svc)
    (throw (ex-info (str "compose service must be a map: " svc-name) {:service svc-name})))
  (when (some? (get svc "build"))
    (throw (ex-info (str "compose service '" svc-name "' must use a pinned image, not 'build'")
                    {:service svc-name})))
  (let [img (get svc "image")]
    (when (or (not (string? img)) (str/blank? img))
      (throw (ex-info (str "compose service '" svc-name "' requires a pinned 'image'")
                      {:service svc-name}))))
  (when (true? (get svc "privileged"))
    (throw (ex-info (str "compose service '" svc-name "' may not set privileged: true")
                    {:service svc-name})))
  (when (seq (get svc "cap_add"))
    (throw (ex-info (str "compose service '" svc-name "' may not add Linux capabilities (cap_add)")
                    {:service svc-name})))
  (when (seq (get svc "devices"))
    (throw (ex-info (str "compose service '" svc-name "' may not attach host devices")
                    {:service svc-name})))
  (when (seq (get svc "volumes_from"))
    (throw (ex-info (str "compose service '" svc-name "' may not use volumes_from")
                    {:service svc-name})))
  (when (seq (get svc "ports"))
    (throw (ex-info (str "compose service '" svc-name "' may not publish host ports; use internal Compose DNS")
                    {:service svc-name})))
  (doseq [k ["pid" "ipc" "uts" "cgroup" "network_mode"]]
    (when (forbidden-namespace-mode? (get svc k))
      (throw (ex-info (str "compose service '" svc-name "' has forbidden " k ": " (get svc k))
                      {:service svc-name :key k :value (get svc k)}))))
  (when (some #(str/includes? (str/lower-case (str %)) "unconfined")
              (get svc "security_opt"))
    (throw (ex-info (str "compose service '" svc-name "' may not disable security_opt (unconfined)")
                    {:service svc-name})))
  (doseq [v (get svc "volumes")]
    (when (host-bind-volume? v)
      (throw (ex-info (str "compose service '" svc-name "' may not declare host bind mounts; Löyly owns room mounts")
                      {:service svc-name :volume v})))))

(defn- resolve-compose-service [services {:keys [service phase role]}]
  (let [svc-names (vec (sort (keys services)))
        explicit (when (and (string? service) (not (str/blank? service))) (str/trim service))
        p (normalize-key phase)
        r (normalize-key role)]
    (cond
      explicit
      (if (contains? services explicit)
        explicit
        (throw (ex-info (str "compose service '" explicit "' not found (available: "
                             (str/join ", " svc-names) ")")
                        {:service explicit :available svc-names})))

      (and (not (str/blank? p)) (contains? services p)) p
      (and (not (str/blank? r)) (contains? services r)) r
      (contains? services "app") "app"
      (contains? services "workspace") "workspace"
      (= 1 (count svc-names)) (first svc-names)
      :else
      (throw (ex-info (str "ambiguous compose services (" (str/join ", " svc-names)
                           "); specify :service or name a service after the phase/role/app")
                      {:available svc-names :phase p :role r})))))

(defn validate-compose-config
  "Validate a resolved Compose JSON config (from `docker compose config --format json`)
   against Löyly clean-room isolation invariants. Returns {:service :services :networks}."
  ([config] (validate-compose-config config nil))
  ([config {:keys [service phase role]}]
   (when-not (map? config)
     (throw (ex-info "compose config must be a map" {})))
   (let [services (get config "services")
         networks (get config "networks")
         volumes (get config "volumes")]
     (when (or (not (map? services)) (empty? services))
       (throw (ex-info "compose config must declare at least one service" {})))
     (doseq [[n-name n-cfg] networks]
       (when (and (map? n-cfg) (true? (get n-cfg "external")))
         (throw (ex-info (str "compose network '" n-name "' may not be external")
                         {:network n-name}))))
     (doseq [[v-name v-cfg] volumes]
       (when (and (map? v-cfg) (true? (get v-cfg "external")))
         (throw (ex-info (str "compose volume '" v-name "' may not be external")
                         {:volume v-name}))))
     (doseq [[s-name s-cfg] services]
       (validate-compose-service! s-name s-cfg))
     {:service (resolve-compose-service services {:service service :phase phase :role role})
      :services (into (sorted-map) (map (fn [[k v]] [k (get v "image")]) services))
      :networks (vec (distinct (conj (vec (sort (keys (or networks {})))) "default")))})))

(defn inspect-compose
  "Normalize and validate a user-proposed Compose YAML via `docker compose config --format json`."
  ([compose-path] (inspect-compose compose-path nil))
  ([compose-path {:keys [service phase role exec-fn]}]
   (let [abs-path (plat/absolutize compose-path)
         _ (when-not (plat/regular-file? abs-path)
             (throw (ex-info (str "compose file does not exist: " abs-path) {:compose abs-path})))
         run (or exec-fn #(plat/exec-sync %))
         res (run ["docker" "compose" "-f" abs-path "config" "--format" "json"])]
     (when-not (zero? (:exit res))
       (throw (ex-info (str "docker compose config failed for " abs-path ": "
                            (str/trim (str (:err res) " " (:out res))))
                       {:compose abs-path :exit (:exit res)})))
     (let [parsed (hjson/read-json (:out res))
           validated (validate-compose-config parsed {:service service :phase phase :role role})]
       (assoc validated
              :compose abs-path
              :compose-sha256 (plat/file-sha256 abs-path))))))

(defn validate-spec
  "Validate and normalize a sandbox execution spec map (keyword or string keys)."
  [raw]
  (when-not (map? raw)
    (throw (ex-info "sandbox spec must be a map" {})))
  (let [backend (normalize-key (or (:backend raw) (get raw "backend") "docker"))
        _ (when-not (some #{backend} BACKENDS)
            (throw (ex-info (str "unknown sandbox backend: " backend " (expected docker|vm|host)")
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
        _ (when (or (empty? cmd) (some #(not (string? %)) cmd))
            (throw (ex-info "sandbox spec requires a non-empty command vector of strings" {})))
        repo (some-> (or (:repo raw) (get raw "repo")) plat/absolutize)
        project (or (:project raw) (get raw "project"))
        compose-raw (or (:compose raw) (get raw "compose")
                        (resolve-project-compose repo project))
        compose (when (and (string? compose-raw) (not (str/blank? compose-raw)))
                  (plat/absolutize compose-raw))
        image (or (:image raw) (get raw "image"))
        _ (when (and (= backend "docker")
                     (nil? compose)
                     (or (not (string? image)) (str/blank? image)))
            (throw (ex-info "docker sandbox requires a pinned :image or :compose file" {})))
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
        user (or (:user raw) (get raw "user"))
        service (or (:service raw) (get raw "service"))
        role (or (:role raw) (get raw "role"))
        phase (or (:phase raw) (get raw "phase"))
        project-name (or (:project-name raw) (get raw "project_name"))
        compose-config (or (:compose-config raw) (get raw "compose_config"))
        env (normalize-env (or (:env raw) (get raw "env")))
        allowed-hosts (vec (or (:allowed-hosts raw) (get raw "allowed_hosts")
                               (if (= network "allow") bh/ALLOWED_HOSTS [])))
        readonly-inputs? (boolean (if (contains? raw :readonly-inputs?)
                                    (:readonly-inputs? raw)
                                    (get raw "readonly_inputs")))]
    {:backend backend
     :network network
     :mounts mounts
     :workdir workdir
     :cmd cmd
     :image image
     :compose compose
     :service (when (and (string? service) (not (str/blank? service))) (str/trim service))
     :role (when role (normalize-key role))
     :phase (when phase (normalize-key phase))
     :project (when (and (string? project) (not (str/blank? project))) (str/trim project))
     :project-name (when (and (string? project-name) (not (str/blank? project-name))) (str/trim project-name))
     :compose-config compose-config
     :room (when room (plat/absolutize room))
     :memory (when (some? memory) (:memory resources))
     :cpus (when (some? cpus) (:cpus resources))
     :pids-limit pids-limit
     :user (when (and (string? user) (not (str/blank? user))) (str/trim user))
     :env env
     :allowed-hosts allowed-hosts
     :readonly-inputs? readonly-inputs?
     :repo repo}))

(defn room-spec
  "Build a canonical sandbox spec for a Löyly room role (:builder|:grader|:blind|:panel)
   or cycle phase (:prepare|:build|:gate|:grade|:blind-review|:panel)."
  [role-or-phase {:keys [backend room work packet candidate worker out image compose service
                         project repo compose-config project-name cmd memory cpus user env network]
                  :or {backend "docker"}}]
  (let [raw-key (normalize-key role-or-phase)
        r (or (get PHASE-ROLES raw-key) raw-key)
        phase (when (contains? PHASE-ROLES raw-key) raw-key)
        common {:backend backend :image image :compose compose :service service
                :project project :repo repo :compose-config compose-config
                :project-name project-name :role r :phase phase
                :memory memory :cpus cpus :user user :env env :cmd cmd}]
    (when-not (some #{r} ROLES)
      (throw (ex-info (str "unknown sandbox room role or phase: " raw-key) {:role raw-key})))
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

(defn spec-from-map
  "Accept either a full sandbox spec map or a phase/role shorthand JSON map."
  [raw]
  (let [rp (or (:phase raw) (get raw "phase") (:role raw) (get raw "role"))
        has-mounts? (seq (or (:mounts raw) (get raw "mounts")))]
    (if (and rp (not has-mounts?))
      (room-spec rp {:backend (or (:backend raw) (get raw "backend") "docker")
                     :room (or (:room raw) (get raw "room"))
                     :work (or (:work raw) (get raw "work"))
                     :packet (or (:packet raw) (get raw "packet"))
                     :candidate (or (:candidate raw) (get raw "candidate"))
                     :worker (or (:worker raw) (get raw "worker"))
                     :out (or (:out raw) (get raw "out"))
                     :image (or (:image raw) (get raw "image"))
                     :compose (or (:compose raw) (get raw "compose"))
                     :service (or (:service raw) (get raw "service"))
                     :project (or (:project raw) (get raw "project"))
                     :repo (or (:repo raw) (get raw "repo"))
                     :compose-config (or (:compose-config raw) (get raw "compose_config"))
                     :project-name (or (:project-name raw) (get raw "project_name"))
                     :cmd (or (:cmd raw) (get raw "cmd"))
                     :memory (or (:memory raw) (get raw "memory"))
                     :cpus (or (:cpus raw) (get raw "cpus"))
                     :user (or (:user raw) (get raw "user"))
                     :env (or (:env raw) (get raw "env"))
                     :network (or (:network raw) (get raw "network"))})
      (validate-spec raw))))

(defn- host-uid-gid []
  (try
    (let [u (plat/exec-sync ["id" "-u"])
          g (plat/exec-sync ["id" "-g"])]
      (when (and (zero? (:exit u)) (zero? (:exit g)))
        (str (str/trim (:out u)) ":" (str/trim (:out g)))))
    (catch #?(:clj Exception :cljs :default) _ nil)))

(defn build-compose-override
  "Build the harness-enforced Compose override map locking down networks, mounts, caps, and user."
  [spec compose-info]
  (let [{:keys [network mounts workdir memory cpus pids-limit user env]} spec
        target (:service compose-info)
        run-user (or user (host-uid-gid))
        vol-specs (mapv (fn [{:keys [host guest readonly?]}]
                          (str host ":" guest ":" (if readonly? "ro" "rw")))
                        mounts)
        target-override (cond-> {"init" true
                                 "cap_drop" ["ALL"]
                                 "pids_limit" pids-limit
                                 "working_dir" workdir}
                          (seq vol-specs) (assoc "volumes" vol-specs)
                          (seq env) (assoc "environment" env)
                          (some? run-user) (assoc "user" run-user)
                          (some? memory) (assoc "mem_limit" memory)
                          (some? cpus) (assoc "cpus" cpus))
        sidecars (into {}
                       (keep (fn [svc]
                               (when-not (= svc target)
                                 [svc {"init" true
                                       "pids_limit" pids-limit}])))
                       (keys (:services compose-info)))
        net-override (when (= network "none")
                       (into {} (map (fn [n] [n {"internal" true}]) (:networks compose-info))))]
    (cond-> {"services" (assoc sidecars target target-override)}
      (seq net-override) (assoc "networks" net-override))))

(defn- compose-project-name [spec]
  (or (:project-name spec)
      (let [tag (str/replace (or (:phase spec) (:role spec) "room") #"[^a-z0-9-]" "")
            short-id (subs (str/replace (plat/random-uuid-str) "-" "") 0 8)]
        (str "loyly-" tag "-" short-id))))

(defn build-command
  "Translate a validated sandbox spec into {:backend :cmd :cwd :env} without side effects."
  ([raw-spec] (build-command raw-spec nil))
  ([raw-spec {:keys [override-path compose-exec-fn]}]
   (let [spec (spec-from-map raw-spec)
         {:keys [backend network mounts workdir cmd image compose service role phase
                 compose-config room memory cpus pids-limit user env allowed-hosts
                 readonly-inputs? repo]} spec]
     (case backend
       "docker"
       (if compose
         (let [compose-info (if compose-config
                              (assoc (validate-compose-config compose-config
                                                              {:service service :phase phase :role role})
                                     :compose compose
                                     :compose-sha256 (when (plat/regular-file? compose)
                                                       (plat/file-sha256 compose)))
                              (inspect-compose compose {:service service :phase phase :role role
                                                        :exec-fn compose-exec-fn}))
               override (build-compose-override spec compose-info)
               proj (compose-project-name spec)
               ov-path (or override-path "<loyly-compose-override.json>")
               base-args ["docker" "compose" "-p" proj "-f" compose "-f" ov-path]
               run-cmd (vec (concat base-args ["run" "--rm" "--no-TTY" (:service compose-info)] cmd))
               down-cmd (vec (concat base-args ["down" "-v" "--remove-orphans"]))]
           {:backend "docker"
            :mode "compose"
            :compose compose
            :compose-sha256 (:compose-sha256 compose-info)
            :service (:service compose-info)
            :services (:services compose-info)
            :project-name proj
            :override override
            :cmd run-cmd
            :teardown-cmd down-cmd
            :cwd (or room (plat/cwd))
            :env {}})
         (let [net-flag (if (= network "none") "none" "bridge")
               run-user (or user (host-uid-gid))
               mount-args (mapcat (fn [{:keys [host guest readonly?]}]
                                    ["-v" (str host ":" guest ":" (if readonly? "ro" "rw"))])
                                  mounts)
               env-args (mapcat (fn [[k v]] ["-e" (str k "=" v)]) (sort-by key env))
               res-args (cond-> []
                          (some? run-user) (into ["--user" run-user])
                          (some? memory) (into ["--memory" memory])
                          (some? cpus) (into ["--cpus" (str cpus)]))
               docker-cmd (vec (concat ["docker" "run" "--rm" "--init"
                                        "--network" net-flag
                                        "--cap-drop" "ALL"
                                        "--pids-limit" (str pids-limit)]
                                       res-args
                                       ["-w" workdir]
                                       mount-args
                                       env-args
                                       [image]
                                       cmd))]
           {:backend "docker"
            :mode "container"
            :cmd docker-cmd
            :cwd (or room (plat/cwd))
            :env {}}))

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
                            "LOYLY_VM_MEMORY" (or memory "16G")
                            "LOYLY_VM_CPUS" (str (or cpus 10))})]
         {:backend "vm"
          :cmd (into ["node" shim room] cmd)
          :cwd pi-dir
          :env vm-env})

       "host"
       (let [cwd (or room (some-> (first mounts) :host) (plat/cwd))]
         {:backend "host"
          :cmd cmd
          :cwd cwd
          :env env})))))

(defn detect-backends
  "Probe which sandbox backends are available on the current host."
  ([] (detect-backends nil))
  ([{:keys [exec-fn exists-fn]}]
   (let [run (or exec-fn #(plat/exec-sync %))
         exists? (or exists-fn plat/exists?)
         docker-res (try (run ["docker" "info" "--format" "{{.ServerVersion}}"])
                         (catch #?(:clj Exception :cljs :default) _ {:exit 1}))
         docker-ok? (zero? (:exit docker-res))
         compose-res (when docker-ok?
                       (try (run ["docker" "compose" "version" "--short"])
                            (catch #?(:clj Exception :cljs :default) _ {:exit 1})))
         compose-ok? (and docker-ok? (zero? (:exit compose-res)))
         qemu-x86? (try (zero? (:exit (run ["which" "qemu-system-x86_64"])))
                        (catch #?(:clj Exception :cljs :default) _ false))
         qemu-arm? (try (zero? (:exit (run ["which" "qemu-system-aarch64"])))
                        (catch #?(:clj Exception :cljs :default) _ false))
         kvm? (boolean (exists? "/dev/kvm"))
         vm-ok? (boolean (or qemu-x86? qemu-arm?))]
     (array-map
      "docker" (cond-> (array-map "available" docker-ok? "isolation" "container-namespaces")
                 docker-ok? (assoc "version" (str/trim (str (:out docker-res)))
                                   "compose" compose-ok?)
                 compose-ok? (assoc "composeVersion" (str/trim (str (:out compose-res)))))
      "vm" (array-map "available" vm-ok? "kvm" kvm? "isolation" "qemu-guest-kernel")
      "host" (array-map "available" true "isolation" "directory-only")
      "recommended" (cond
                      docker-ok? "docker"
                      (and vm-ok? kvm?) "vm"
                      :else "host")))))

(defn exec!
  "Validate mounts on disk and execute a sandbox spec via `exec-fn` or `plat/exec-sync`."
  ([raw-spec] (exec! raw-spec nil))
  ([raw-spec {:keys [exec-fn compose-exec-fn]}]
   (let [spec (spec-from-map raw-spec)
         _ (doseq [{:keys [host]} (:mounts spec)]
             (when-not (plat/exists? host)
               (throw (ex-info (str "sandbox host mount path does not exist: " host) {:host host}))))
         runner (or exec-fn
                    (fn [{:keys [cmd cwd env]}]
                      (plat/exec-sync cmd {:dir cwd
                                           :env (merge (plat/getenv) env)})))]
     (if (and (= "docker" (:backend spec)) (:compose spec))
       (let [ov-path (plat/path (plat/temp-dir)
                                (str "loyly-compose-override-" (plat/random-uuid-str) ".json"))
             plan (build-command spec {:override-path ov-path :compose-exec-fn compose-exec-fn})]
         (plat/write-text ov-path (str (hjson/compact-json (:override plan)) "\n"))
         (try
           (let [res (runner plan)]
             (assoc res
                    :backend (:backend plan)
                    :mode "compose"
                    :service (:service plan)
                    :compose-sha256 (:compose-sha256 plan)
                    :cmd (:cmd plan)))
           (finally
             (try
               (runner (assoc plan :cmd (:teardown-cmd plan)))
               (catch #?(:clj Exception :cljs :default) _ nil))
             (try
               (plat/delete-tree ov-path)
               (catch #?(:clj Exception :cljs :default) _ nil)))))
       (let [plan (build-command spec)
             res (runner plan)]
         (assoc res
                :backend (:backend plan)
                :cmd (:cmd plan)))))))
