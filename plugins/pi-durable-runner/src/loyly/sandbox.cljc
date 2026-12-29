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
            [loyly.hjson :as hjson]
            [loyly.platform :as plat]))

(def ^:private GUEST_WORKSPACE "/workspace")
(def ^:private GUEST_USER "root")
(def ^:private ALLOWED_HOSTS ["registry.npmjs.org" "repo1.maven.org" "repo.clojars.org" "github.com"])

(defn- check-resource-match! [re val msg data]
  (when-not (re-matches re (str val))
    (throw (ex-info (str msg ": " val) data))))

(defn- validate-vm-resources [env]
  (let [mem (or (get env "LOYLY_VM_MEMORY") "16G")
        cpus-raw (str (or (get env "LOYLY_VM_CPUS") "10"))]
    (check-resource-match! #"^[1-9]\d*[GMK]$" mem "invalid LOYLY_VM_MEMORY" {:memory mem})
    (check-resource-match! #"^[1-9]\d*$" cpus-raw "invalid LOYLY_VM_CPUS" {:cpus cpus-raw})
    {:memory mem :cpus (plat/parse-long-strict cpus-raw)}))

(def BACKENDS ["docker" "vm" "host"])
(def ROLES ["builder" "grader" "blind" "panel"])
(def PHASE-ROLES
  {"prepare" "builder" "build" "builder" "gate" "builder"
   "grade" "grader" "blind-review" "blind" "panel" "panel"})
(def DEFAULT-COMPOSE-SERVICE "app")
(def ^:private safe-env-key #"^[A-Za-z_][A-Za-z0-9_]*$")

(defn- check!
  ([ok? msg] (check! ok? msg {}))
  ([ok? msg data] (when-not ok? (throw (ex-info msg data)))))

(defn- non-blank [v]
  (when (and (string? v) (not (str/blank? v))) (str/trim v)))

(defn- normalize-key [v]
  (cond (keyword? v) (name v) (string? v) (str/trim v) :else ""))

(defn- keywordize-keys [m]
  (into {} (map (fn [[k v]] [(keyword (str/replace (normalize-key k) "_" "-")) v])) m))

(defn- valid-guest-path? [p]
  (and (string? p) (str/starts-with? p "/") (not (some #{".."} (str/split p #"/")))))

(defn- normalize-mount [m]
  (let [km (keywordize-keys m)
        host (:host km)
        guest (:guest km)
        ro? (boolean (if (contains? km :readonly?) (:readonly? km) (:readonly km)))]
    (check! (some? (non-blank host)) "sandbox mount requires a host path" {:mount m})
    (check! (valid-guest-path? guest)
            (str "sandbox guest mount must be an absolute path without '..': " guest) {:mount m})
    {:host (plat/absolutize host) :guest guest :readonly? ro?}))

(defn- normalize-env [env]
  (into {}
        (map (fn [[k v]]
               (let [ks (normalize-key k)]
                 (check! (re-matches safe-env-key ks) (str "invalid sandbox env key: " ks) {:key ks})
                 [ks (str v)])))
        (or env {})))

(defn project-compose-path
  "Conventional per-project Compose path: <repo>/harness/project/<project>/compose.yml."
  [repo project]
  (when (and (non-blank repo) (non-blank project))
    (let [p (plat/path repo "harness" "project" project "compose.yml")]
      (when (plat/regular-file? p) p))))

(defn- host-bind-volume? [v]
  (let [src (if (map? v) (str (or (get v "source") (:source v) "")) (first (str/split (str v) #":")))]
    (or (and (map? v) (= "bind" (normalize-key (or (get v "type") (:type v)))))
        (str/includes? (str v) "docker.sock")
        (some #(str/starts-with? src %) ["/" "." "~"]))))

(defn- forbidden-namespace-mode? [v]
  (or (= v "host") (str/starts-with? v "container:") (str/starts-with? v "service:")))

(defn- validate-compose-networks! [config]
  (doseq [[n cfg] (get config "networks")]
    (check! (and (= n "default") (not (and (map? cfg) (true? (get cfg "external")))))
            (str "compose must use only the default network (found: " n ")") {:network n})))

(defn- validate-compose-volumes! [config]
  (doseq [[v cfg] (get config "volumes")]
    (check! (not (and (map? cfg) (true? (get cfg "external"))))
            (str "compose volume '" v "' may not be external") {:volume v})))

(defn- validate-compose-service! [s-name svc]
  (check! (nil? (get svc "build")) (str "compose service '" s-name "' must use a pinned image, not 'build'") {:service s-name})
  (check! (some? (non-blank (get svc "image"))) (str "compose service '" s-name "' requires a pinned 'image'") {:service s-name})
  (check! (not (true? (get svc "privileged"))) (str "compose service '" s-name "' may not set privileged: true") {:service s-name})
  (doseq [k ["cap_add" "devices" "ports" "volumes_from"]]
    (check! (empty? (get svc k)) (str "compose service '" s-name "' may not set '" k "'") {:service s-name :key k}))
  (doseq [k ["pid" "ipc" "uts" "cgroup" "network_mode"]
          :let [v (normalize-key (get svc k))]]
    (check! (not (forbidden-namespace-mode? v))
            (str "compose service '" s-name "' has forbidden " k ": " v) {:service s-name :key k}))
  (check! (not (some #(str/includes? (str/lower-case (str %)) "unconfined") (get svc "security_opt")))
          (str "compose service '" s-name "' may not disable security_opt") {:service s-name})
  (check! (not (some host-bind-volume? (get svc "volumes")))
          (str "compose service '" s-name "' may not declare host bind mounts") {:service s-name}))

(defn validate-compose-config
  "Enforce Löyly clean-room conventions on a resolved Compose JSON config
   (from `docker compose config --format json`)."
  ([config] (validate-compose-config config DEFAULT-COMPOSE-SERVICE))
  ([config service]
   (let [svc-target (or (non-blank service) DEFAULT-COMPOSE-SERVICE)
         services (when (map? config) (get config "services"))]
     (check! (and (map? services) (seq services)) "compose config must declare at least one service")
     (check! (contains? services svc-target)
             (str "compose service '" svc-target "' not found (convention default: app)")
             {:service svc-target :available (vec (sort (keys services)))})
     (validate-compose-networks! config)
     (validate-compose-volumes! config)
     (doseq [[s-name svc] services]
       (validate-compose-service! s-name svc))
     {:service svc-target
      :services (into (sorted-map) (map (fn [[k v]] [k (get v "image")]) services))})))

(defn inspect-compose
  "Resolve and validate a project compose.yml via `docker compose config --format json`."
  ([compose-path] (inspect-compose compose-path DEFAULT-COMPOSE-SERVICE))
  ([compose-path service]
   (let [abs-path (plat/absolutize compose-path)]
     (check! (plat/regular-file? abs-path) (str "compose file does not exist: " abs-path) {:compose abs-path})
     (let [res (plat/exec-sync ["docker" "compose" "-f" abs-path "config" "--format" "json"])]
       (check! (zero? (:exit res))
               (str "docker compose config failed: " (str/trim (str (:err res) " " (:out res))))
               {:compose abs-path :exit (:exit res)})
       (assoc (validate-compose-config (hjson/read-json (:out res)) service)
              :compose abs-path :compose-sha256 (plat/file-sha256 abs-path))))))

(defn- validate-spec-fields! [{:keys [backend network guests workdir cmd compose image room pids-limit]}]
  (check! (some #{backend} BACKENDS) (str "unknown sandbox backend: " backend " (expected docker|vm|host)") {:backend backend})
  (check! (#{"none" "allow"} network) (str "invalid sandbox network mode: " network " (expected none|allow)") {:network network})
  (check! (= (count guests) (count (set guests))) "sandbox guest mount paths must be unique" {:guests guests})
  (check! (valid-guest-path? workdir) (str "invalid sandbox workdir: " workdir) {:workdir workdir})
  (check! (and (seq cmd) (every? string? cmd)) "sandbox spec requires a non-empty command vector of strings")
  (check! (or (not= backend "docker") compose (non-blank image)) "docker sandbox requires a pinned :image or :compose file")
  (check! (or (not= backend "vm") (non-blank room)) "vm sandbox requires a :room or primary mount")
  (check! (and (integer? pids-limit) (>= pids-limit 16)) "sandbox pids_limit must be an integer >= 16" {:pids-limit pids-limit}))

(defn- resolve-spec-resources [memory cpus]
  (validate-vm-resources (cond-> {}
                              (some? memory) (assoc "LOYLY_VM_MEMORY" (str memory))
                              (some? cpus) (assoc "LOYLY_VM_CPUS" (str cpus)))))

(defn- readonly-inputs-flag [km]
  (boolean (if (contains? km :readonly-inputs?) (:readonly-inputs? km) (:readonly-inputs km))))

(defn- build-validated-spec [km {:keys [backend network mounts workdir cmd repo compose room pids-limit]}]
  (let [memory (:memory km)
        cpus (:cpus km)
        resources (resolve-spec-resources memory cpus)]
    {:backend backend :network network :mounts mounts :workdir workdir :cmd cmd
     :image (:image km) :compose compose :service (or (non-blank (:service km)) DEFAULT-COMPOSE-SERVICE)
     :role (some-> (:role km) normalize-key) :phase (some-> (:phase km) normalize-key)
     :project-name (non-blank (:project-name km))
     :room (when room (plat/absolutize room))
     :memory (when (some? memory) (:memory resources))
     :cpus (when (some? cpus) (:cpus resources))
     :pids-limit pids-limit :user (non-blank (:user km))
     :env (normalize-env (:env km))
     :allowed-hosts (vec (or (:allowed-hosts km) (if (= network "allow") ALLOWED_HOSTS [])))
     :readonly-inputs? (readonly-inputs-flag km)
     :repo repo}))

(defn- resolve-compose-path [km repo]
  (some-> (non-blank (or (:compose km) (project-compose-path repo (:project km)))) plat/absolutize))

(defn- extract-spec-base [km]
  (let [d (merge {:backend "docker" :network "none" :mounts [] :workdir GUEST_WORKSPACE
                  :cmd [] :pids-limit 256}
                 (into {} (remove (comp nil? val) km)))
        mounts (mapv normalize-mount (:mounts d))
        repo (some-> (:repo d) plat/absolutize)]
    {:backend (normalize-key (:backend d))
     :network (normalize-key (:network d))
     :mounts mounts
     :guests (mapv :guest mounts)
     :workdir (:workdir d)
     :cmd (vec (:cmd d))
     :repo repo
     :compose (resolve-compose-path d repo)
     :image (:image d)
     :room (or (:room d) (some-> (first mounts) :host))
     :pids-limit (:pids-limit d)}))

(defn validate-spec
  "Validate and normalize a sandbox execution spec map (keyword or string keys)."
  [raw]
  (check! (map? raw) "sandbox spec must be a map")
  (let [km (keywordize-keys raw)
        base (extract-spec-base km)]
    (validate-spec-fields! base)
    (build-validated-spec km base)))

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
    (check! (some #{r} ROLES) (str "unknown sandbox room role or phase: " raw-key) {:role raw-key})
    (validate-spec
     (case r
       "builder" (assoc common :room (:room km)
                        :mounts [{:host (:room km) :guest GUEST_WORKSPACE :readonly? false}]
                        :workdir GUEST_WORKSPACE :network (or (:network km) "none"))
       "grader" (assoc common :room (:room km)
                       :mounts (cond-> [{:host (plat/path (:room km) "plan") :guest (str GUEST_WORKSPACE "/plan") :readonly? true}
                                        {:host (plat/path (:room km) "impl") :guest (str GUEST_WORKSPACE "/impl") :readonly? true}]
                                 (:work km) (conj {:host (:work km) :guest (str GUEST_WORKSPACE "/work") :readonly? false}))
                       :workdir GUEST_WORKSPACE :readonly-inputs? true :network "none")
       "blind" (assoc common :room (:packet km)
                      :mounts [{:host (:packet km) :guest GUEST_WORKSPACE :readonly? true}]
                      :workdir GUEST_WORKSPACE :readonly-inputs? true :network "none")
       "panel" (assoc common :room (:candidate km)
                      :mounts [{:host (:candidate km) :guest "/candidate" :readonly? true}
                               {:host (:worker km) :guest "/worker" :readonly? true}
                               {:host (:out km) :guest "/out" :readonly? false}]
                      :workdir "/out" :readonly-inputs? true :network "none")))))

(defn spec-from-map
  "Accept either a full sandbox spec map or a phase/role shorthand map."
  [raw]
  (let [km (keywordize-keys raw)
        rp (or (:phase km) (:role km))]
    (if (and rp (empty? (:mounts km))) (room-spec rp km) (validate-spec km))))

(defn- probe-cmd [run cmd]
  (try (run cmd) (catch #?(:clj Exception :cljs :default) _ {:exit 1})))

(defn- host-uid-gid []
  (let [u (probe-cmd plat/exec-sync ["id" "-u"])
        g (probe-cmd plat/exec-sync ["id" "-g"])]
    (when (and (zero? (:exit u)) (zero? (:exit g)))
      (str (str/trim (:out u)) ":" (str/trim (:out g))))))

(defn- format-mount [{:keys [host guest readonly?]}]
  (str host ":" guest ":" (if readonly? "ro" "rw")))

(defn build-compose-override
  "Pure Compose override locking down the target service and default network."
  [{:keys [service network mounts workdir memory cpus pids-limit user env]}]
  (let [run-user (or user (host-uid-gid))
        vols (mapv format-mount mounts)
        svc (cond-> {"init" true "cap_drop" ["ALL"] "pids_limit" pids-limit "working_dir" workdir}
              (seq vols) (assoc "volumes" vols)
              (seq env) (assoc "environment" env)
              (some? run-user) (assoc "user" run-user)
              (some? memory) (assoc "mem_limit" memory)
              (some? cpus) (assoc "cpus" cpus))]
    (cond-> {"services" {service svc}}
      (= network "none") (assoc "networks" {"default" {"internal" true}}))))

(defn- compose-project-name [{:keys [project-name phase role]}]
  (or project-name
      (str "loyly-" (str/replace (or phase role "room") #"[^a-z0-9-]" "")
           "-" (subs (str/replace (plat/random-uuid-str) "-" "") 0 8))))

(defn- build-docker-compose-command [{:keys [compose service room cmd] :as spec} override-path]
  (let [proj (compose-project-name spec)
        base ["docker" "compose" "-p" proj "-f" compose "-f" (or override-path "<loyly-compose-override.json>")]]
    {:backend "docker" :mode "compose" :compose compose :service service :project-name proj
     :override (build-compose-override spec)
     :cmd (vec (concat base ["run" "--rm" "--no-TTY" service] cmd))
     :teardown-cmd (vec (concat base ["down" "-v" "--remove-orphans"]))
     :cwd (or room (plat/cwd)) :env {}}))

(defn- build-docker-container-command
  [{:keys [network mounts workdir cmd image room memory cpus pids-limit user env]}]
  (let [run-user (or user (host-uid-gid))
        res-args (cond-> []
                   (some? run-user) (into ["--user" run-user])
                   (some? memory) (into ["--memory" memory])
                   (some? cpus) (into ["--cpus" (str cpus)]))]
    {:backend "docker" :mode "container"
     :cmd (vec (concat ["docker" "run" "--rm" "--init"
                        "--network" (if (= network "none") "none" "bridge")
                        "--cap-drop" "ALL" "--pids-limit" (str pids-limit)]
                       res-args ["-w" workdir]
                       (mapcat #(vector "-v" (format-mount %)) mounts)
                       (mapcat (fn [[k v]] ["-e" (str k "=" v)]) (sort-by key env))
                       [image] cmd))
     :cwd (or room (plat/cwd)) :env {}}))

(defn- build-vm-command [{:keys [workdir cmd room memory cpus env allowed-hosts readonly-inputs? repo]}]
  (let [pi-dir (if repo (plat/path repo "harness" "pi-durable") (plat/path "harness" "pi-durable"))]
    {:backend "vm"
     :cmd (into ["node" (plat/path pi-dir "gondolin-vm.ts") room] cmd)
     :cwd pi-dir
     :env (merge env {"LOYLY_GUEST_WORKSPACE" workdir "LOYLY_GUEST_USER" GUEST_USER
                      "LOYLY_ALLOWED_HOSTS" (hjson/compact-json allowed-hosts)
                      "LOYLY_ROOM_READONLY_INPUTS" (if readonly-inputs? "1" "0")
                      "LOYLY_VM_MEMORY" (or memory "16G") "LOYLY_VM_CPUS" (str (or cpus 10))})}))

(defn build-command
  "Purely translate a sandbox spec into {:backend :cmd :cwd :env} with zero side effects."
  ([raw-spec] (build-command raw-spec nil))
  ([raw-spec {:keys [override-path]}]
   (let [spec (spec-from-map raw-spec)]
     (case (:backend spec)
       "docker" (if (:compose spec)
                  (build-docker-compose-command spec override-path)
                  (build-docker-container-command spec))
       "vm" (build-vm-command spec)
       "host" {:backend "host" :cmd (:cmd spec)
               :cwd (or (:room spec) (some-> (first (:mounts spec)) :host) (plat/cwd))
               :env (:env spec)}))))

(defn detect-backends
  "Probe which sandbox backends are available on the current host."
  ([] (detect-backends nil))
  ([{:keys [exec-fn exists-fn]}]
   (let [run (or exec-fn #(plat/exec-sync %))
         exists? (or exists-fn plat/exists?)
         docker-res (probe-cmd run ["docker" "info" "--format" "{{.ServerVersion}}"])
         docker-ok? (zero? (:exit docker-res))
         compose-res (when docker-ok? (probe-cmd run ["docker" "compose" "version" "--short"]))
         compose-ok? (and docker-ok? (zero? (:exit compose-res)))
         qemu-ok? (boolean (some #(zero? (:exit (probe-cmd run ["which" %])))
                                 ["qemu-system-x86_64" "qemu-system-aarch64"]))
         kvm? (boolean (exists? "/dev/kvm"))]
     (array-map
      "docker" (cond-> (array-map "available" docker-ok? "isolation" "container-namespaces")
                 docker-ok? (assoc "version" (str/trim (str (:out docker-res))) "compose" compose-ok?)
                 compose-ok? (assoc "composeVersion" (str/trim (str (:out compose-res)))))
      "vm" (array-map "available" qemu-ok? "kvm" kvm? "isolation" "qemu-guest-kernel")
      "host" (array-map "available" true "isolation" "directory-only")
      "recommended" (cond docker-ok? "docker" (and qemu-ok? kvm?) "vm" :else "host")))))

(defn- cleanup-compose-exec! [runner plan ov-path]
  (try (runner (assoc plan :cmd (:teardown-cmd plan))) (catch #?(:clj Exception :cljs :default) _ nil))
  (try (plat/delete-tree ov-path) (catch #?(:clj Exception :cljs :default) _ nil)))

(defn- exec-compose! [spec runner inspect?]
  (let [info (when inspect? (inspect-compose (:compose spec) (:service spec)))
        ov-path (plat/path (plat/temp-dir) (str "loyly-compose-override-" (plat/random-uuid-str) ".json"))
        plan (build-command spec {:override-path ov-path})]
    (plat/write-text ov-path (str (hjson/compact-json (:override plan)) "\n"))
    (try
      (let [res (runner plan)]
        (cond-> (assoc res :backend "docker" :mode "compose" :service (:service plan) :cmd (:cmd plan))
          info (assoc :compose-sha256 (:compose-sha256 info))))
      (finally
        (cleanup-compose-exec! runner plan ov-path)))))

(defn exec!
  "Validate mounts (and compose.yml when used) on disk, then execute the sandbox spec."
  ([raw-spec] (exec! raw-spec nil))
  ([raw-spec {:keys [exec-fn]}]
   (let [spec (spec-from-map raw-spec)
         runner (or exec-fn (fn [{:keys [cmd cwd env]}]
                              (plat/exec-sync cmd {:dir cwd :env (merge (plat/getenv) env)})))]
     (doseq [{:keys [host]} (:mounts spec)]
       (check! (plat/exists? host) (str "sandbox host mount path does not exist: " host) {:host host}))
     (if (and (= "docker" (:backend spec)) (:compose spec))
       (exec-compose! spec runner (nil? exec-fn))
       (let [plan (build-command spec)
             res (runner plan)]
         (assoc res :backend (:backend plan) :cmd (:cmd plan)))))))
