(ns loyly.sandbox
  "Unified room sandbox abstraction across docker (single container or per-project Compose),
   Gondolin vm, and host (.cljc).

   Conventions for per-project Compose stacks:
     - File path : harness/project/<project>/compose.yml (or explicit :compose)
     - Service   : `app` by default (or explicit :service)
     - Network   : Compose `default` network, locked to `internal: true` unless :network \"allow\"
     - Mounts    : owned by Löyly via generated override (:ro inputs, :rw work/out)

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

(def DEFAULT-COMPOSE-SERVICE "app")

(def ^:private safe-env-key #"^[A-Za-z_][A-Za-z0-9_]*$")

(defn- normalize-key [v]
  (cond
    (keyword? v) (name v)
    (string? v) (str/trim v)
    :else ""))

(defn- keywordize-keys [m]
  (into {}
        (map (fn [[k v]]
               [(keyword (str/replace (normalize-key k) "_" "-")) v]))
        m))

(defn- valid-guest-path? [p]
  (and (string? p)
       (str/starts-with? p "/")
       (not (some #{".."} (str/split p #"/")))))

(defn- normalize-mount [m]
  (let [km (keywordize-keys m)
        host (:host km)
        guest (:guest km)
        ro? (boolean (if (contains? km :readonly?) (:readonly? km) (:readonly km)))]
    (when (or (not (string? host)) (str/blank? host))
      (throw (ex-info "sandbox mount requires a host path" {:mount m})))
    (when-not (valid-guest-path? guest)
      (throw (ex-info (str "sandbox guest mount must be an absolute path without '..': " guest)
                      {:mount m})))
    {:host (plat/absolutize host) :guest guest :readonly? ro?}))

(defn- normalize-env [env]
  (into {}
        (map (fn [[k v]]
               (let [ks (normalize-key k)]
                 (when-not (re-matches safe-env-key ks)
                   (throw (ex-info (str "invalid sandbox env key: " ks) {:key ks})))
                 [ks (str v)])))
        (or env {})))

(defn project-compose-path
  "Conventional per-project Compose path: <repo>/harness/project/<project>/compose.yml."
  [repo project]
  (when (and (string? repo) (not (str/blank? repo))
             (string? project) (not (str/blank? project)))
    (let [p (plat/path repo "harness" "project" project "compose.yml")]
      (when (plat/regular-file? p) p))))

(defn- host-bind-volume? [v]
  (let [src (if (map? v) (str (or (get v "source") (:source v) "")) (first (str/split (str v) #":")))]
    (or (and (map? v) (= "bind" (normalize-key (or (get v "type") (:type v)))))
        (str/includes? (str v) "docker.sock")
        (some #(str/starts-with? src %) ["/" "." "~"]))))

(defn validate-compose-config
  "Enforce Löyly clean-room conventions on a resolved Compose JSON config
   (from `docker compose config --format json`)."
  ([config] (validate-compose-config config DEFAULT-COMPOSE-SERVICE))
  ([config service]
   (let [svc-target (if (and (string? service) (not (str/blank? service)))
                      (str/trim service)
                      DEFAULT-COMPOSE-SERVICE)
         services (when (map? config) (get config "services"))]
     (when (or (not (map? services)) (empty? services))
       (throw (ex-info "compose config must declare at least one service" {})))
     (when-not (contains? services svc-target)
       (throw (ex-info (str "compose service '" svc-target "' not found (convention default: app)")
                       {:service svc-target :available (vec (sort (keys services)))})))
     (doseq [[n cfg] (get config "networks")]
       (when (or (not= n "default") (and (map? cfg) (true? (get cfg "external"))))
         (throw (ex-info (str "compose must use only the default network (found: " n ")") {:network n}))))
     (doseq [[v cfg] (get config "volumes")]
       (when (and (map? cfg) (true? (get cfg "external")))
         (throw (ex-info (str "compose volume '" v "' may not be external") {:volume v}))))
     (doseq [[s-name svc] services]
       (when (some? (get svc "build"))
         (throw (ex-info (str "compose service '" s-name "' must use a pinned image, not 'build'") {:service s-name})))
       (when (or (not (string? (get svc "image"))) (str/blank? (get svc "image")))
         (throw (ex-info (str "compose service '" s-name "' requires a pinned 'image'") {:service s-name})))
       (when (true? (get svc "privileged"))
         (throw (ex-info (str "compose service '" s-name "' may not set privileged: true") {:service s-name})))
       (doseq [k ["cap_add" "devices" "ports" "volumes_from"]]
         (when (seq (get svc k))
           (throw (ex-info (str "compose service '" s-name "' may not set '" k "'") {:service s-name :key k}))))
       (doseq [k ["pid" "ipc" "uts" "cgroup" "network_mode"]]
         (let [v (normalize-key (get svc k))]
           (when (or (= v "host") (str/starts-with? v "container:") (str/starts-with? v "service:"))
             (throw (ex-info (str "compose service '" s-name "' has forbidden " k ": " v) {:service s-name :key k})))))
       (when (some #(str/includes? (str/lower-case (str %)) "unconfined") (get svc "security_opt"))
         (throw (ex-info (str "compose service '" s-name "' may not disable security_opt") {:service s-name})))
       (when (some host-bind-volume? (get svc "volumes"))
         (throw (ex-info (str "compose service '" s-name "' may not declare host bind mounts") {:service s-name}))))
     {:service svc-target
      :services (into (sorted-map) (map (fn [[k v]] [k (get v "image")]) services))})))

(defn inspect-compose
  "Resolve and validate a project compose.yml via `docker compose config --format json`."
  ([compose-path] (inspect-compose compose-path DEFAULT-COMPOSE-SERVICE))
  ([compose-path service]
   (let [abs-path (plat/absolutize compose-path)]
     (when-not (plat/regular-file? abs-path)
       (throw (ex-info (str "compose file does not exist: " abs-path) {:compose abs-path})))
     (let [res (plat/exec-sync ["docker" "compose" "-f" abs-path "config" "--format" "json"])]
       (when-not (zero? (:exit res))
         (throw (ex-info (str "docker compose config failed: " (str/trim (str (:err res) " " (:out res))))
                         {:compose abs-path :exit (:exit res)})))
       (assoc (validate-compose-config (hjson/read-json (:out res)) service)
              :compose abs-path
              :compose-sha256 (plat/file-sha256 abs-path))))))

(defn validate-spec
  "Validate and normalize a sandbox execution spec map (keyword or string keys)."
  [raw]
  (when-not (map? raw)
    (throw (ex-info "sandbox spec must be a map" {})))
  (let [km (keywordize-keys raw)
        backend (normalize-key (or (:backend km) "docker"))
        _ (when-not (some #{backend} BACKENDS)
            (throw (ex-info (str "unknown sandbox backend: " backend " (expected docker|vm|host)")
                            {:backend backend})))
        network (normalize-key (or (:network km) "none"))
        _ (when-not (#{"none" "allow"} network)
            (throw (ex-info (str "invalid sandbox network mode: " network " (expected none|allow)")
                            {:network network})))
        mounts (mapv normalize-mount (or (:mounts km) []))
        guests (mapv :guest mounts)
        _ (when-not (= (count guests) (count (set guests)))
            (throw (ex-info "sandbox guest mount paths must be unique" {:guests guests})))
        workdir (or (:workdir km) bh/GUEST_WORKSPACE)
        _ (when-not (valid-guest-path? workdir)
            (throw (ex-info (str "invalid sandbox workdir: " workdir) {:workdir workdir})))
        cmd (vec (or (:cmd km) []))
        _ (when (or (empty? cmd) (some #(not (string? %)) cmd))
            (throw (ex-info "sandbox spec requires a non-empty command vector of strings" {})))
        repo (some-> (:repo km) plat/absolutize)
        compose-raw (or (:compose km) (project-compose-path repo (:project km)))
        compose (when (and (string? compose-raw) (not (str/blank? compose-raw)))
                  (plat/absolutize compose-raw))
        image (:image km)
        _ (when (and (= backend "docker")
                     (nil? compose)
                     (or (not (string? image)) (str/blank? image)))
            (throw (ex-info "docker sandbox requires a pinned :image or :compose file" {})))
        room (or (:room km) (some-> (first mounts) :host))
        _ (when (and (= backend "vm") (or (not (string? room)) (str/blank? room)))
            (throw (ex-info "vm sandbox requires a :room or primary mount" {})))
        memory (:memory km)
        cpus (:cpus km)
        resources (bh/validate-vm-resources
                   (cond-> {}
                     (some? memory) (assoc "LOYLY_VM_MEMORY" (str memory))
                     (some? cpus) (assoc "LOYLY_VM_CPUS" (str cpus))))
        pids-limit (or (:pids-limit km) 256)
        _ (when (or (not (integer? pids-limit)) (< pids-limit 16))
            (throw (ex-info "sandbox pids_limit must be an integer >= 16" {:pids-limit pids-limit})))
        service (let [s (:service km)]
                  (if (and (string? s) (not (str/blank? s))) (str/trim s) DEFAULT-COMPOSE-SERVICE))
        user (:user km)
        allowed-hosts (vec (or (:allowed-hosts km) (if (= network "allow") bh/ALLOWED_HOSTS [])))]
    {:backend backend
     :network network
     :mounts mounts
     :workdir workdir
     :cmd cmd
     :image image
     :compose compose
     :service service
     :role (some-> (:role km) normalize-key)
     :phase (some-> (:phase km) normalize-key)
     :project-name (when (and (string? (:project-name km)) (not (str/blank? (:project-name km))))
                     (str/trim (:project-name km)))
     :room (when room (plat/absolutize room))
     :memory (when (some? memory) (:memory resources))
     :cpus (when (some? cpus) (:cpus resources))
     :pids-limit pids-limit
     :user (when (and (string? user) (not (str/blank? user))) (str/trim user))
     :env (normalize-env (:env km))
     :allowed-hosts allowed-hosts
     :readonly-inputs? (boolean (if (contains? km :readonly-inputs?)
                                  (:readonly-inputs? km)
                                  (:readonly-inputs km)))
     :repo repo}))

(defn room-spec
  "Build a canonical sandbox spec for a Löyly room role (:builder|:grader|:blind|:panel)
   or cycle phase (:prepare|:build|:gate|:grade|:blind-review|:panel)."
  [role-or-phase opts]
  (let [km (keywordize-keys (or opts {}))
        raw-key (normalize-key role-or-phase)
        r (or (get PHASE-ROLES raw-key) raw-key)
        common (merge {:backend "docker"}
                      (dissoc km :room :work :packet :candidate :worker :out :mounts)
                      {:role r :phase (when (contains? PHASE-ROLES raw-key) raw-key)})]
    (when-not (some #{r} ROLES)
      (throw (ex-info (str "unknown sandbox room role or phase: " raw-key) {:role raw-key})))
    (validate-spec
     (case r
       "builder"
       (assoc common
              :room (:room km)
              :mounts [{:host (:room km) :guest bh/GUEST_WORKSPACE :readonly? false}]
              :workdir bh/GUEST_WORKSPACE
              :network (or (:network km) "none"))

       "grader"
       (assoc common
              :room (:room km)
              :mounts (cond-> [{:host (plat/path (:room km) "plan")
                                :guest (str bh/GUEST_WORKSPACE "/plan")
                                :readonly? true}
                               {:host (plat/path (:room km) "impl")
                                :guest (str bh/GUEST_WORKSPACE "/impl")
                                :readonly? true}]
                        (:work km) (conj {:host (:work km)
                                          :guest (str bh/GUEST_WORKSPACE "/work")
                                          :readonly? false}))
              :workdir bh/GUEST_WORKSPACE
              :readonly-inputs? true
              :network "none")

       "blind"
       (assoc common
              :room (:packet km)
              :mounts [{:host (:packet km) :guest bh/GUEST_WORKSPACE :readonly? true}]
              :workdir bh/GUEST_WORKSPACE
              :readonly-inputs? true
              :network "none")

       "panel"
       (assoc common
              :room (:candidate km)
              :mounts [{:host (:candidate km) :guest "/candidate" :readonly? true}
                       {:host (:worker km) :guest "/worker" :readonly? true}
                       {:host (:out km) :guest "/out" :readonly? false}]
              :workdir "/out"
              :readonly-inputs? true
              :network "none")))))

(defn spec-from-map
  "Accept either a full sandbox spec map or a phase/role shorthand map."
  [raw]
  (let [km (keywordize-keys raw)
        rp (or (:phase km) (:role km))]
    (if (and rp (empty? (:mounts km)))
      (room-spec rp km)
      (validate-spec km))))

(defn- host-uid-gid []
  (try
    (let [u (plat/exec-sync ["id" "-u"])
          g (plat/exec-sync ["id" "-g"])]
      (when (and (zero? (:exit u)) (zero? (:exit g)))
        (str (str/trim (:out u)) ":" (str/trim (:out g)))))
    (catch #?(:clj Exception :cljs :default) _ nil)))

(defn build-compose-override
  "Pure Compose override locking down the target service and default network."
  [{:keys [service network mounts workdir memory cpus pids-limit user env]}]
  (let [run-user (or user (host-uid-gid))
        vols (mapv (fn [{:keys [host guest readonly?]}]
                     (str host ":" guest ":" (if readonly? "ro" "rw")))
                   mounts)
        svc (cond-> {"init" true
                     "cap_drop" ["ALL"]
                     "pids_limit" pids-limit
                     "working_dir" workdir}
              (seq vols) (assoc "volumes" vols)
              (seq env) (assoc "environment" env)
              (some? run-user) (assoc "user" run-user)
              (some? memory) (assoc "mem_limit" memory)
              (some? cpus) (assoc "cpus" cpus))]
    (cond-> {"services" {service svc}}
      (= network "none") (assoc "networks" {"default" {"internal" true}}))))

(defn- compose-project-name [{:keys [project-name phase role]}]
  (or project-name
      (let [tag (str/replace (or phase role "room") #"[^a-z0-9-]" "")
            short-id (subs (str/replace (plat/random-uuid-str) "-" "") 0 8)]
        (str "loyly-" tag "-" short-id))))

(defn build-command
  "Purely translate a sandbox spec into {:backend :cmd :cwd :env} with zero side effects."
  ([raw-spec] (build-command raw-spec nil))
  ([raw-spec {:keys [override-path]}]
   (let [spec (spec-from-map raw-spec)
         {:keys [backend network mounts workdir cmd image compose service
                 room memory cpus pids-limit user env allowed-hosts
                 readonly-inputs? repo]} spec]
     (case backend
       "docker"
       (if compose
         (let [proj (compose-project-name spec)
               ov-path (or override-path "<loyly-compose-override.json>")
               base ["docker" "compose" "-p" proj "-f" compose "-f" ov-path]]
           {:backend "docker"
            :mode "compose"
            :compose compose
            :service service
            :project-name proj
            :override (build-compose-override spec)
            :cmd (vec (concat base ["run" "--rm" "--no-TTY" service] cmd))
            :teardown-cmd (vec (concat base ["down" "-v" "--remove-orphans"]))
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
                          (some? cpus) (into ["--cpus" (str cpus)]))]
           {:backend "docker"
            :mode "container"
            :cmd (vec (concat ["docker" "run" "--rm" "--init"
                               "--network" net-flag
                               "--cap-drop" "ALL"
                               "--pids-limit" (str pids-limit)]
                              res-args
                              ["-w" workdir]
                              mount-args
                              env-args
                              [image]
                              cmd))
            :cwd (or room (plat/cwd))
            :env {}}))

       "vm"
       (let [pi-dir (if repo
                      (plat/path repo "harness" "pi-durable")
                      (plat/path "harness" "pi-durable"))]
         {:backend "vm"
          :cmd (into ["node" (plat/path pi-dir "gondolin-vm.ts") room] cmd)
          :cwd pi-dir
          :env (merge env
                      {"LOYLY_GUEST_WORKSPACE" workdir
                       "LOYLY_GUEST_USER" bh/GUEST_USER
                       "LOYLY_ALLOWED_HOSTS" (hjson/compact-json allowed-hosts)
                       "LOYLY_ROOM_READONLY_INPUTS" (if readonly-inputs? "1" "0")
                       "LOYLY_VM_MEMORY" (or memory "16G")
                       "LOYLY_VM_CPUS" (str (or cpus 10))})})

       "host"
       {:backend "host"
        :cmd cmd
        :cwd (or room (some-> (first mounts) :host) (plat/cwd))
        :env env}))))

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
         qemu-ok? (boolean (or (try (zero? (:exit (run ["which" "qemu-system-x86_64"])))
                                    (catch #?(:clj Exception :cljs :default) _ false))
                               (try (zero? (:exit (run ["which" "qemu-system-aarch64"])))
                                    (catch #?(:clj Exception :cljs :default) _ false))))
         kvm? (boolean (exists? "/dev/kvm"))]
     (array-map
      "docker" (cond-> (array-map "available" docker-ok? "isolation" "container-namespaces")
                 docker-ok? (assoc "version" (str/trim (str (:out docker-res)))
                                   "compose" compose-ok?)
                 compose-ok? (assoc "composeVersion" (str/trim (str (:out compose-res)))))
      "vm" (array-map "available" qemu-ok? "kvm" kvm? "isolation" "qemu-guest-kernel")
      "host" (array-map "available" true "isolation" "directory-only")
      "recommended" (cond
                      docker-ok? "docker"
                      (and qemu-ok? kvm?) "vm"
                      :else "host")))))

(defn exec!
  "Validate mounts (and compose.yml when used) on disk, then execute the sandbox spec."
  ([raw-spec] (exec! raw-spec nil))
  ([raw-spec {:keys [exec-fn]}]
   (let [spec (spec-from-map raw-spec)
         _ (doseq [{:keys [host]} (:mounts spec)]
             (when-not (plat/exists? host)
               (throw (ex-info (str "sandbox host mount path does not exist: " host) {:host host}))))
         runner (or exec-fn
                    (fn [{:keys [cmd cwd env]}]
                      (plat/exec-sync cmd {:dir cwd
                                           :env (merge (plat/getenv) env)})))]
     (if (and (= "docker" (:backend spec)) (:compose spec))
       (let [info (when-not exec-fn (inspect-compose (:compose spec) (:service spec)))
             ov-path (plat/path (plat/temp-dir)
                                (str "loyly-compose-override-" (plat/random-uuid-str) ".json"))
             plan (build-command spec {:override-path ov-path})]
         (plat/write-text ov-path (str (hjson/compact-json (:override plan)) "\n"))
         (try
           (let [res (runner plan)]
             (cond-> (assoc res :backend "docker" :mode "compose"
                            :service (:service plan) :cmd (:cmd plan))
               info (assoc :compose-sha256 (:compose-sha256 info))))
           (finally
             (try (runner (assoc plan :cmd (:teardown-cmd plan)))
                  (catch #?(:clj Exception :cljs :default) _ nil))
             (try (plat/delete-tree ov-path)
                  (catch #?(:clj Exception :cljs :default) _ nil)))))
       (let [plan (build-command spec)
             res (runner plan)]
         (assoc res :backend (:backend plan) :cmd (:cmd plan)))))))
